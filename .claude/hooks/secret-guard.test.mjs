// secret-guard 검증 — 값은 모두 가짜다
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { dumpsSecretFile, extractSecrets, redact, shouldBlock } from './secret-guard.mjs';

const YML = 'src/main/resources/application-local.yml';

test('통째로 출력하는 명령은 막는다', () => {
  for (const c of [
    `cat ${YML}`, `cd x && cat ${YML} | grep url`, `sed -E 's/((key|secret)[a-z-]*: *).+/\\1***/I' ${YML}`,
    `head -5 "${YML}"`, 'cat .env', 'cat ../kista-ui/.env.local', 'base64 < .env', 'cat src/main/resources/application*.yml',
    'type src\\main\\resources\\application-local.yml', 'Get-Content .env', 'LANG=C cat .env', 'echo "$X"; (cat .env)',
    `sed -n 's/x/i/p' ${YML}`, `grep -n token ${YML}`, 'grep . .env', "ssh kista-server 'cat /opt/x/.env'",
    'find .. -name .env | xargs cat', "find .. -name '.env*' -exec cat {} +", 'echo "$(cat ../fida/.env)"',
    "bash -c 'cat ../fida/.env'", 'docker exec c cat /app/.env', 'timeout 5 cat .env', 'cat ../kista-ui/{.env,.env.local}',
    "grep -v '^url:' .env", "grep -A9 '^url:' .env", "grep -e '^url:' -e . .env", "grep -E '^url:|.' .env", 'grep name .env', 'rg -L . .env',
    'cat <<EOF | bash\ncat .env\nEOF', 'X=1 bash <<EOF\ncat .env\nEOF', 'cut -d, -f1 .env', 'cut -f1 .env',
    'cut -d= -f2 .env', 'cut -d= -f1,2 .env', 'sort .env', "ssh h <<'EOF'\ncat /opt/.env\nEOF", 'cd a && bash -s <<EOF\ncat .env\nEOF',
    '$x = Get-Content ..\\fida\\.env', 'X=1 cat .env', "ssh h 'cd /a && cat .env'",
  ]) assert.equal(dumpsSecretFile(c), true, c);
});

test('필요한 줄만 뽑기·수정·무관한 파일은 허용한다', () => {
  for (const c of [
    `grep -nE '^ *(url|role):' ${YML}`, `ls -l ${YML}`, `sed -i '' 's/a/b/' ${YML}`, 'cat .env.example',
    'cat src/main/resources/application.yml', 'cat > .env', `git check-ignore -v ${YML}`, 'cut -d= -f1 .env',
    'cat docs/a.md; grep -c x .env', 'cat process.env.md', 'grep -c x .env',
    "jq '.env' .claude/settings.json", 'tail -100 logs/application*.log', "cat > a.md <<'EOF'\ncat .env\nEOF",
    "find . -name '*.md' | xargs cat", "ssh h 'ls -l /opt/.env'", 'docker compose --env-file .env up -d',
    'node x.mjs .env', 'git add .env.example', `git commit -m "docs: ${YML} 설명"`, 'grep -E "^(url|role)=" .env', 'grep -rl x .env',
    'KISTA_ROLE=all java -jar app.jar',
  ]) assert.equal(dumpsSecretFile(c), false, c);
});

test('Read·IDE 읽기 도구도 막는다', () => {
  assert.equal(shouldBlock('Read', { file_path: `/a/${YML}` }), true);
  assert.equal(shouldBlock('Read', { file_path: 'C:\\w\\.env' }), true);
  assert.equal(shouldBlock('mcp__idea__read_file', { path: YML }), true);
  assert.equal(shouldBlock('Read', { file_path: '/a/.env.example' }), false);
  assert.equal(shouldBlock('mcp__idea__execute_tool', { command: `read_file --file_path ${YML}` }), true);
  assert.equal(shouldBlock('Read', null), false);
  assert.equal(shouldBlock('Grep', { path: YML, pattern: '.', output_mode: 'content' }), true);
  assert.equal(shouldBlock('Grep', { glob: '.env*', pattern: 'x', output_mode: 'content' }), true);
  assert.equal(shouldBlock('Grep', { path: YML, pattern: '^ *(url|role):', output_mode: 'content' }), false);
  assert.equal(shouldBlock('Grep', { path: YML, pattern: '^url:', output_mode: 'content', '-A': 9 }), true);
  assert.equal(shouldBlock('Grep', { path: YML, pattern: '.' }), false);
  assert.equal(shouldBlock('Edit', { file_path: `/a/${YML}` }), false);
});

test('키 이름과 상관없이 값으로 가리고 비밀이 아닌 값은 둔다', () => {
  const secrets = extractSecrets([
    '  url: ${DB_URL:jdbc:postgresql://localhost:5432/kistadb}', '  weird-name: abcdefgh1234 # 주석', "  jwk: '{\"d\":\"dddddddddddddddddddddddd\"}'",
    'export TOKEN="env-secret-1"', 'REDIS_URL=redis://u:pw@h:1', 'x: ${Y:default-secret}', 'show: true', 'ddl-auto: validate',
  ].join('\r\n'));
  const out = redact({ stdout: 'abcdefgh1234 dddddddddddddddddddddddd env-secret-1 redis://u:pw@h:1 default-secret jdbc:postgresql://localhost:5432/kistadb true validate', isImage: false }, secrets);
  assert.equal(out.stdout, `${Array(5).fill('[비밀값 가림]').join(' ')} jdbc:postgresql://localhost:5432/kistadb true validate`);
  assert.equal(out.isImage, false);
});

test('값 추출: 주석·블록·목록·URL 비밀번호는 잡고 흔한 값은 둔다', () => {
  const secrets = extractSecrets(['# token: old-secret-value-123', 'key: |', '  block-secret-value-123', '  - list-secret-value-123',
    'url: jdbc:postgresql://h/db?user=a&password=pw-secret-123', 'jwk: "{\\"d\\":\\"eeeeeeeeeeeeeeeeeeeeeeee\\"}"',
    'NODE_ENV=development', 'password: postgres', 'U=http://localhost:3000', 'DIR=/data/ocr-archive'].join('\n'));
  for (const v of ['old-secret-value-123', 'block-secret-value-123', 'list-secret-value-123', 'pw-secret-123', 'eeeeeeeeeeeeeeeeeeeeeeee']) {
    assert.ok(secrets.includes(v), v);
  }
  const plain = 'Up postgres:16 development http://localhost:3000/login /data/ocr-archive/x';
  assert.equal(redact(plain, secrets), plain);
});

test('END 없는 private key는 키 본문까지만 가린다', () => {
  assert.equal(redact(`-----BEGIN PRIVATE KEY-----\n${'A'.repeat(64)}\nnext line`, []), '[비밀값 가림]\nnext line');
});

test('파일에 없는 private key도 형식으로 가린다', () => {
  for (const nl of ['\n', '\\n']) {
    assert.equal(redact(`a -----BEGIN PRIVATE KEY-----${nl}QUJD${nl}-----END PRIVATE KEY----- b`, []), 'a [비밀값 가림] b');
  }
});

test('훅 프로세스 입출력', () => {
  const dir = mkdtempSync(join(tmpdir(), 'secret guard-')); // 공백 있는 경로
  try {
    mkdirSync(join(dir, 'src/main/resources'), { recursive: true });
    writeFileSync(join(dir, YML), 'some:\n  thing: fake-secret-value\n');
    symlinkSync(fileURLToPath(new URL('.', import.meta.url)), join(dir, 'hooks-link'), 'junction'); // 링크 경로 실행
    const run = (event) => {
      const r = spawnSync(process.execPath, [join(dir, 'hooks-link', 'secret-guard.mjs')],
        { input: JSON.stringify({ cwd: dir, ...event }), encoding: 'utf8', env: { ...process.env, CLAUDE_PROJECT_DIR: dir } });
      assert.equal(r.status, 0, r.stderr);
      return r.stdout && JSON.parse(r.stdout).hookSpecificOutput;
    };
    assert.equal(run({ hook_event_name: 'PreToolUse', tool_name: 'Bash', tool_input: { command: 'cat .env' } }).permissionDecision, 'deny');
    assert.equal(run({ hook_event_name: 'PreToolUse', tool_name: 'Bash', tool_input: { command: 'ls' } }), '');
    assert.deepEqual(run({ hook_event_name: 'PostToolUse', tool_name: 'Bash', tool_response: { stdout: 'v=fake-secret-value', stderr: '' } }).updatedToolOutput,
      { stdout: 'v=[비밀값 가림]', stderr: '' });
    assert.equal(run({ hook_event_name: 'PostToolUse', tool_name: 'Bash', tool_response: { stdout: 'ok' } }), '');
  } finally {
    rmSync(dir, { recursive: true });
  }
});

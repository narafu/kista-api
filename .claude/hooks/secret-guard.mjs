// 비밀값 파일(application-local.yml·.env*)이 Claude 세션에 노출되는 것을 막는다.
// PreToolUse: 파일을 통째로 출력하는 호출을 차단, PostToolUse: 출력에 섞인 실제 비밀값을 가린다.
// 외부 의존성 없이 Node만 쓴다(macOS·Windows 공통). 테스트: node --test .claude/hooks/secret-guard.test.mjs
import { readFileSync, readdirSync, realpathSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { pathToFileURL } from 'node:url';

const MASK = '[비밀값 가림]';
const MIN_SECRET_LENGTH = 8; // 이보다 짧은 값은 일반 단어와 겹쳐 가리지 않는다
const CONFIG_DIR = 'src/main/resources';

const SIBLING_REPOS = ['kista-api', 'kista-ui', 'kista-infra', 'fida']; // 한 세션에서 함께 다루는 레포

// 비밀값 파일 이름 — .env.example은 제외, application*.yml 같은 glob은 포함
const SECRET_FILE = /(?:^|[\s\/\\'"=:<@{,])(?:application-local\.ya?ml|application[^\s'"\/\\]*[*?{\[][^\s'"\/\\]*(?:ya?ml|\*)|\.env(?!\.example)(?:[.*][\w.*-]*)?)(?=$|[\s'"`)\]};,])/i;
// 내용을 그대로 내보내는 명령(read_file은 IDE 도구 이름)
const DUMP_COMMAND = /^(?:cat|tac|nl|head|tail|less|more|bat|sed|awk|gawk|strings|xxd|od|hexdump|base64|jq|yq|diff|cut|sort|uniq|paste|column|rev|fold|type|gc|get-content|read_file)(?:\.exe)?$/i;
const SEARCH_COMMAND = /^(?:[ef]?grep|rg|select-string|sls)(?:\.exe)?$/i;
// 인자로 받은 다른 명령을 실행하는 명령
const WRAPPER_COMMAND = /^(?:ssh|docker|bash|sh|zsh|xargs|find|timeout|nohup|sudo|command|env|time|eval|powershell|pwsh|wsl)(?:\.exe)?$/i;
const PEM = /-----BEGIN [A-Z ]*PRIVATE KEY-----(?:[\s\S]{0,8000}?-----END [A-Z ]*PRIVATE KEY-----|(?:(?:\\n|\s)+[A-Za-z0-9+\/=]{16,})*)/g;
// 비밀이 아닌 설정 키 — 정확히 일치할 때만 제외하고 나머지 값은 모두 비밀로 본다
const SAFE_KEY = /^(?:url|base-url|username|host|port|role|name|ddl-auto|allowed-origins|(?:DB|REDIS|API_BASE)_URL|DB_USERNAME|CORS_ALLOWED_ORIGINS)$/;

// 따옴표 밖의 ; | & 줄바꿈 괄호에서만 명령을 나눈다(sed 's/(a|b)//' 같은 인자를 쪼개지 않게)
export function splitCommands(command) {
  const parts = [''];
  let quote = null;
  for (let i = 0; i < command.length; i++) {
    const c = command[i];
    if (quote) {
      if (c === quote) quote = null;
      else if (c === '\\' && quote === '"') parts[parts.length - 1] += command[i++];
    } else if (c === '"' || c === "'") {
      quote = c;
    } else if (';|&\n()`'.includes(c)) {
      parts.push('');
      continue;
    }
    parts[parts.length - 1] += command[i] ?? '';
  }
  return parts.map((p) => p.trim()).filter(Boolean);
}

const commandName = (word = '') => word.replace(/^['"]|['"]$/g, '').split(/[\/\\]/).pop();

// 검색은 개수·파일명만 내거나, 줄 시작에 고정한 안전한 키만 찾을 때 허용한다(예: '^ *(url|role):').
// 모르는 옵션(-v·-A·-f·-e 등)은 거부한다 — 실패로 끝난 명령의 출력은 PostToolUse가 가릴 수 없다
function isSafePattern(pattern) {
  const m = pattern.match(/^\^(?: \*|\\s\*|\[\[:space:\]\]\*)?(?:\(([\w|-]+)\)|([\w-]+))[:=]?$/);
  return !!m && (m[1] ?? m[2]).split('|').every((k) => SAFE_KEY.test(k));
}

function isSafeSearch(part) {
  const flags = part.replace(/(['"]).*?\1/g, ' ').split(/\s+/).filter((w) => w.startsWith('-'));
  if (flags.some((f) => /^(?:-[nEiFowrhHs]*[clq][nEiFowrhHsclq]*|--count|--quiet|--files-with-matches|-Quiet)$/.test(f))) return true;
  if (!flags.every((f) => /^(?:-[nEiowrhHs]+|--color(?:=\w+)?|-Pattern|-Path)$/.test(f))) return false;
  return isSafePattern(part.match(/(['"])(.*?)\1/)?.[2] ?? part.split(/\s+/).slice(1).find((w) => !w.startsWith('-')) ?? '');
}

function partDumps(part) {
  const readPart = part
    .replace(/\d*>{1,2}\s*("[^"]*"|'[^']*'|[^\s"']+)/g, ' ') // 출력 리다이렉트 대상은 쓰기라 제외
    .replace(/^(?:\s*(?:\w+=\S*\s+|\$\w+\s*=\s*|(?:do|then|else|!|\{)\s+))+/, ''); // 대입·예약어
  const name = commandName(readPart.trim().split(/\s+/)[0]);
  if (WRAPPER_COMMAND.test(name)) {
    // 안쪽 명령이 따옴표에 들어 있을 수 있어 벗기고, 출력 명령이 시작하는 자리마다 다시 본다
    const inner = readPart.trim().replace(/['"]/g, ' ');
    return splitCommands(inner).some((p) => {
      const words = p.split(/\s+/);
      const hasFile = SECRET_FILE.test(p);
      return words.some((w, i) => i > 0 && (DUMP_COMMAND.test(commandName(w)) || SEARCH_COMMAND.test(commandName(w)))
        && (partDumps(words.slice(i).join(' ')) || (hasFile && /^(?:find)$/.test(name))))
        || (words.length > 0 && DUMP_COMMAND.test(commandName(words[0])) && partDumps(p));
    });
  }
  const target = /^[jy]q/i.test(name) ? readPart.replace(/(['"]).*?\1/, ' ') : readPart; // jq '.env' 필터는 파일이 아니다
  if (!SECRET_FILE.test(target)) return false;
  if (SEARCH_COMMAND.test(name)) return !isSafeSearch(readPart);
  if (/^cut/i.test(name) && /\s-d\s*['"]?[=:]['"]?\s+-f\s*1(?=\s|$)/.test(readPart)) return false; // 키 이름만 출력
  return DUMP_COMMAND.test(name) && !(/^sed/i.test(name) && /\s(?:-[a-zA-Z]*i|--in-place)/.test(readPart)); // sed -i는 출력 없는 수정
}

export function dumpsSecretFile(command) {
  // heredoc 본문은 글이라 빼되, 셸·ssh처럼 본문을 실행하는 명령이면 남겨서 검사한다
  const text = command.replace(/^([^\n]*)(<<-?\s*(['"]?)(\w+)\3[^\n]*)\n([\s\S]*?)\n[ \t]*\4(?=\s|$)/gm, (all, before, op) => {
    const runs = splitCommands(before + op).some((c) => WRAPPER_COMMAND.test(commandName(c.replace(/^(?:\w+=\S*\s+)+/, '').split(/\s+/)[0])));
    return runs ? all : before + op; // cat <<EOF | bash 처럼 뒤에서 실행하는 경우 포함
  });
  const parts = splitCommands(text);
  const substitutions = [...text.matchAll(/\$\(([^()]*)\)/g)].map((m) => m[1]);
  if (substitutions.some((c) => splitCommands(c).some(partDumps)) || parts.some(partDumps)) return true;
  // find … .env | xargs cat — 파일 이름과 출력 명령이 다른 조각에 있다
  return SECRET_FILE.test(text) && parts.some((p) => /^xargs\s/.test(p)
    && p.split(/\s+/).some((w) => DUMP_COMMAND.test(w) || SEARCH_COMMAND.test(w)));
}

export function shouldBlock(toolName, input) {
  if (typeof input?.command === 'string') return dumpsSecretFile(input.command);
  if (toolName === 'Grep') {
    return input?.output_mode === 'content' && [input.path, input.glob].some((v) => SECRET_FILE.test(v ?? '')) 
      && (['-A', '-B', '-C', 'context', 'multiline'].some((k) => input[k]) || !isSafePattern(input.pattern ?? '')); // 앞뒤 줄까지 나오면 안전하지 않다
  }
  if (!/read_file|^Read$/.test(toolName)) return false;
  return Object.values(input ?? {}).some((v) => typeof v === 'string' && SECRET_FILE.test(v));
}

// JSON 값(JWK·서비스 계정)은 조각만 출력돼도 가리도록 안쪽 문자열까지 모은다
function jsonLeaves(value) {
  if (typeof value === 'string') return value.length >= 20 && !/^https?:/.test(value) ? [value] : [];
  return value && typeof value === 'object' ? Object.values(value).flatMap(jsonLeaves) : [];
}

// 가리면 정상 출력이 망가지는 값 — 자격증명 없는 URL, 파일 경로, 소문자로만 된 흔한 단어(postgres·development)
function isOrdinary(value) {
  if (/:\/\/[^\/\s]*:[^\/\s]*@|(?:password|secret|token|key)=/i.test(value)) return false;
  if (value.length < 60 && /^(?:~|\.{1,2})?(?:\/[\w.-]+)+\/?$/.test(value)) return true; // 파일 경로
  return /^(?:jdbc:)?[a-z]+:\/\/\S*$/i.test(value) || /^[a-z]{1,15}$/.test(value);
}

export function extractSecrets(text) {
  const secrets = new Set();
  const add = (value) => {
    if (value.length >= MIN_SECRET_LENGTH && !isOrdinary(value)) secrets.add(value);
  };
  for (const line of text.split(/\r?\n/)) {
    const body = line.replace(/^\s*(?:#\s*)?(?:-\s+)?/, ''); // 주석 처리한 옛 값·목록 항목도 본다
    const m = body.match(/^(?:export\s+)?([\w.-]+)\s*[:=]\s*(\S.*)$/);
    if (!m) {
      if (/^\S{16,}$/.test(body)) add(body); // YAML 블록·목록의 값
      continue;
    }
    let value = m[2].trim();
    const quoted = value.match(/^(['"])(.*)\1(?:\s+#.*)?$/);
    value = quoted ? quoted[2] : value.replace(/\s+#.*$/, '');
    value = value.replace(/^\$\{[^:}]*:?(.*)\}$/, '$1'); // ${ENV:기본값} → 기본값
    const urlPassword = value.match(/[?&]password=([^&\s]+)|:\/\/[^\/\s:]*:([^@\/\s]+)@/i);
    if (urlPassword) add(urlPassword[1] ?? urlPassword[2]);
    else if (SAFE_KEY.test(m[1])) continue;
    add(value);
    if (value.startsWith('{')) {
      try {
        jsonLeaves(JSON.parse(quoted?.[1] === '"' ? value.replaceAll('\\"', '"') : value)).forEach(add);
      } catch { /* JSON이 아니면 전체 값만 가린다 */ }
    }
  }
  return [...secrets].sort((a, b) => b.length - a.length); // 긴 값부터 바꿔야 일부만 남지 않는다
}

export function redact(value, secrets) {
  if (typeof value === 'string') {
    return secrets.reduce((s, secret) => s.replaceAll(secret, MASK), value.replace(PEM, MASK));
  }
  if (Array.isArray(value)) return value.map((v) => redact(v, secrets));
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, redact(v, secrets)]));
  }
  return value;
}

function loadSecrets(dirs) {
  const files = dirs.flatMap((dir) => {
    let envFiles = [];
    try {
      envFiles = readdirSync(dir).filter((f) => /^\.env/.test(f) && f !== '.env.example');
    } catch { /* 없는 디렉토리는 건너뛴다 */ }
    return [...envFiles, `${CONFIG_DIR}/application-local.yml`].map((f) => join(dir, f));
  });
  const text = files.map((f) => {
    try {
      return readFileSync(f, 'utf8');
    } catch {
      return ''; // 이 PC에 없는 파일
    }
  });
  return extractSecrets(text.join('\n'));
}

function main() {
  const event = JSON.parse(readFileSync(0, 'utf8'));
  let output;
  if (event.hook_event_name === 'PreToolUse' && shouldBlock(event.tool_name, event.tool_input)) {
    output = {
      permissionDecision: 'deny',
      permissionDecisionReason: '비밀값 파일(application-local.yml·.env)은 통째로 출력하지 않는다. 비밀이 아닌 항목만 grep으로 뽑는다. 예: grep -nE "^ *(url|role):" <파일>',
    };
  } else if (event.hook_event_name === 'PostToolUse') {
    const root = process.env.CLAUDE_PROJECT_DIR ?? event.cwd;
    const dirs = [...new Set([root, event.cwd, ...SIBLING_REPOS.map((r) => join(dirname(root), r))].filter(Boolean))];
    const redacted = redact(event.tool_response, loadSecrets(dirs));
    if (JSON.stringify(redacted) !== JSON.stringify(event.tool_response)) output = { updatedToolOutput: redacted };
  }
  if (output) {
    process.stdout.write(JSON.stringify({ hookSpecificOutput: { hookEventName: event.hook_event_name, ...output } }));
  }
}

// 링크 경로로 실행해도 main이 돌도록 실제 경로로 비교한다
if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href) main();

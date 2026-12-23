#!/usr/bin/env bash
# 05 R7(⑦) — 패키지 루트 com.kista.{api,tradingcore,shared}.<모듈> → com.kista.<모듈> 일괄 rename.
#
# 손으로 만든 rename 커밋은 다른 브랜치와 거의 모든 파일에서 충돌한다. 그래서 R7은 "그때의 main에서 이 스크립트를 다시 돌린 결과"를 한 커밋으로 배포한다.
# 미리 만든 시험 결과 커밋을 병합하지 않는다. 절차·매핑·EPR 주의는 docs/superpowers/plans/2026-12-03-05-r-module-restructure.md "R7 실행 기록".
#
# 사용: 저장소 루트, 깨끗한 작업 트리에서 `scripts/r7/package-rename.sh` → 결과를 확인하고 `./gradlew test integration bootJar` 뒤 한 커밋.
# 하는 일: (1) git mv로 디렉터리 이동 (2) 정해진 범위의 텍스트에서 FQCN·경로 문자열 치환 (3) 루트 전용 손질(앱 진입점·테스트 부트스트랩)
#   (4) 남은 옛 루트 문자열을 찾아 있으면 목록을 찍고 실패.
# 고정 이력 문서(docs/superpowers/**)는 그때의 기록이라 고치지 않는다.
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"
SELF=scripts/r7/package-rename.sh

die() { echo "r7-rename: $*" >&2; exit 1; }

[ -z "$(git status --porcelain)" ] || die "작업 트리가 깨끗하지 않다 — 커밋하거나 치우고 다시 돌린다"
for root in api tradingcore shared; do
  [ -d "src/main/java/com/kista/$root" ] || die "src/main/java/com/kista/$root 가 없다 — 이미 돌렸거나 구조가 바뀌었다"
done

# ── 1. 이동 ────────────────────────────────────────────────────────────────
# 특수 매핑(같은 이름 충돌·테스트 지원 묶음) — 일반 규칙보다 먼저
#   tradingcore.notify(id trading-notify) → tradingnotify : api.notify와 이름이 같다. 두 notify 병합은 ⑦ 뒤 13 U5(Q-38)
#   테스트 지원 3개 → support.{engine,web,shared} : 묶음 경계(엔진·shared 테스트 ↛ web 테스트 지원)를 패키지로 남긴다
# "from:to" 쌍 — macOS 기본 bash 3.2에는 연관 배열(declare -A)이 없다
SPECIAL=(
  tradingcore/notify:tradingnotify
  tradingcore/support:support/engine
  api/support:support/web
  shared/support:support/shared
)

move() { # $1 from $2 to (com/kista 기준 상대)
  local base=$1 from=$2 to=$3
  [ -e "$base/$from" ] || return 0
  [ ! -e "$base/$to" ] || die "$base/$to 가 이미 있다 — 매핑 충돌($from)"
  mkdir -p "$(dirname "$base/$to")"
  git mv "$base/$from" "$base/$to"
}

for set in main test; do
  base=src/$set/java/com/kista
  [ -d "$base" ] || continue
  for pair in "${SPECIAL[@]}"; do move "$base" "${pair%%:*}" "${pair#*:}"; done
  for root in api tradingcore shared; do
    [ -d "$base/$root" ] || continue
    # 루트 바로 아래 파일(ApiApplication, 루트 테스트)은 com.kista로
    for f in "$base/$root"/*; do
      [ -e "$f" ] || continue
      name=$(basename "$f")
      move "$base" "$root/$name" "$name"
    done
    [ -z "$(ls -A "$base/$root" 2>/dev/null)" ] || die "$base/$root 가 비지 않았다"
    rmdir "$base/$root" 2>/dev/null || true
  done
done

# 모듈 문서: docs/agents/modules/<루트>/<ID>.md → docs/agents/modules/<파일>.md (tradingcore/notify.md → trading-notify.md)
mdbase=docs/agents/modules
move "$mdbase" tradingcore/notify.md trading-notify.md
for root in api tradingcore shared; do
  [ -d "$mdbase/$root" ] || continue
  for f in "$mdbase/$root"/*; do move "$mdbase" "$root/$(basename "$f")" "$(basename "$f")"; done
  rmdir "$mdbase/$root"
done

# ── 2. 문자열 치환 ─────────────────────────────────────────────────────────
# 범위: 코드·설정·배포 스크립트·에이전트 지침·문서. docs/superpowers(이력)와 Flyway 마이그레이션(체크섬)은 제외
CODE=(src .github deploy scripts build.gradle.kts settings.gradle.kts)
PROSE=(.claude docs README.md CLAUDE.md)
EXCLUDE=(':!:docs/superpowers' ":!:$SELF" ':!:src/main/resources/db')
FILES=() # mapfile -d는 bash 4.4부터라 read 루프로 모은다. grep -Z는 BSD에서 압축 해제라 --null을 쓴다
while IFS= read -r -d '' f; do FILES+=("$f"); done < <(git ls-files -z -- "${CODE[@]}" "${PROSE[@]}" "${EXCLUDE[@]}" | xargs -0 grep -Il --null -e 'kista' -e 'modules/' 2>/dev/null || true)
[ "${#FILES[@]}" -gt 0 ] || die "치환 대상 파일이 없다"

perl -pi -e '
  # 특수 매핑 먼저(점 표기·경로 표기)
  s/\bcom\.kista\.tradingcore\.notify\b/com.kista.tradingnotify/g;
  s/\bcom\.kista\.tradingcore\.support\b/com.kista.support.engine/g;
  s/\bcom\.kista\.api\.support\b/com.kista.support.web/g;
  s/\bcom\.kista\.shared\.support\b/com.kista.support.shared/g;
  s{\bcom/kista/tradingcore/notify\b}{com/kista/tradingnotify}g;
  s{\bcom/kista/tradingcore/support\b}{com/kista/support/engine}g;
  s{\bcom/kista/api/support\b}{com/kista/support/web}g;
  s{\bcom/kista/shared/support\b}{com/kista/support/shared}g;
  # 일반 규칙: 루트 세그먼트 하나를 뺀다
  s/\bcom\.kista\.(?:api|tradingcore|shared)\.(?=[A-Za-z_])/com.kista./g;
  s{\bcom/kista/(?:api|tradingcore|shared)/(?=[A-Za-z_])}{com/kista/}g;
  # 루트 패키지 자체에 있던 클래스(ApiApplication·루트 테스트)
  s/^package com\.kista\.(?:api|tradingcore|shared);/package com.kista;/;
  # 모듈 문서 경로
  s{\bmodules/tradingcore/notify\.md\b}{modules/trading-notify.md}g;
  s{\bmodules/(?:api|tradingcore|shared)/}{modules/}g;
' "${FILES[@]}"

# 모듈 CLAUDE.md의 @import 상대 경로 — 파일이 한 단계 올라왔으니 저장소 루트까지 깊이를 다시 센다
while IFS= read -r -d '' md; do
  depth=$(( $(tr -cd '/' <<<"$(dirname "$md")" | wc -c) + 1 ))
  up=$(printf '../%.0s' $(seq 1 "$depth"))
  UP=$up perl -pi -e 's{^\@(?:\.\./)+docs/}{\@$ENV{UP}docs/}' "$md"
done < <(git ls-files -z -- 'src/**/CLAUDE.md')

# ── 3. 루트 전용 손질 ───────────────────────────────────────────────────────
app=src/main/java/com/kista/ApiApplication.java
[ -f "$app" ] || die "$app 가 없다"
# 진입점이 com.kista로 올라와 Modulith 기준 패키지가 모든 모듈을 덮는다 — additionalPackages 불필요
grep -q '@Modulithic(additionalPackages' "$app" || die "$app 의 @Modulithic(additionalPackages ...) 줄을 못 찾았다"
perl -0pi -e 's/\@Modulithic\(additionalPackages = \{[^}]*\}\)/\@Modulithic/; s/Modulith 검증 모델에는 shared·tradingcore를 포함한다\./진입점이 com.kista라 Modulith 검증 모델이 모든 모듈을 덮는다./' "$app"
# 테스트 부트스트랩: com.kista에 ApiApplication이 오므로 상향 탐색이 바로 찾는다. 같은 패키지에 @SpringBootConfiguration 둘이면 탐색이 실패한다
if [ -f src/test/java/com/kista/KistaTestApplication.java ]; then
  git rm -qf src/test/java/com/kista/KistaTestApplication.java
fi

# ── 4. 남은 옛 루트 문자열 ──────────────────────────────────────────────────
# 코드·설정에 남으면 실패, 문서 문장(옛 루트를 설명하는 글)에 남으면 목록만 찍는다 — 문서는 R7 커밋에서 손으로 고친다
git add -A -- "${CODE[@]}" "${PROSE[@]}"
OLD='com[./]kista[./](api|tradingcore|shared)\b|KistaTestApplication|modules/(api|tradingcore|shared)/'
prose_left=$(git grep -nE "$OLD" -- "${PROSE[@]}" "${EXCLUDE[@]}" || true)
if [ -n "$prose_left" ]; then
  echo "r7-rename: 문서에 옛 루트 문자열이 남았다(손으로 고칠 것):"
  echo "$prose_left"
fi
code_left=$(git grep -nE "$OLD" -- "${CODE[@]}" "${EXCLUDE[@]}" || true)
if [ -n "$code_left" ]; then
  echo "$code_left"
  die "코드·설정에 옛 루트 문자열이 남았다 — 위 줄을 손으로 고치거나 이 스크립트에 규칙을 더한다"
fi
echo "r7-rename: 완료 — git status로 이동을 보고, ./gradlew test integration bootJar 뒤 한 커밋으로 묶는다"

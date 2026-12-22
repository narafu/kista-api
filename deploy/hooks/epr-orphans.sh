#!/usr/bin/env bash
# 배포하려는 커밋(EPR_REF, 기본 HEAD)의 소스에서 미완료 EPR row가 참조하는 이벤트 클래스·리스너 클래스·리스너 메서드를 찾을 수 없으면
# 그 row를 출력하고 exit 1 — 재발행 role 재기동 시 ClassNotFoundException 반복이나 영구 미매칭 고아가 된다.
# @DurableEventListener가 붙지 않은 리스너(알림)의 row도 막는다 — 재발행이 그런 리스너를 찾지 못해 계속 실패한다.
# 이벤트·리스너 패키지 이동·개명 커밋을 배포 전에 잡기 위한 검사. 정리 절차 → docs/agents/docker-infra.md "배포 직전 EPR 정리 런북".
#
# 사용: EPR_REF=<sha> epr-orphans.sh   (stdin: "event_type|listener_id" — pre-apply.sh가 서버 event_publication에서 조회)
#   listener_id 형식: com.kista.x.Listener.method(com.kista.y.SomeEvent)
set -euo pipefail

ref=${EPR_REF:-HEAD}

# FQCN → 소스 파일(서브프로젝트 무관). 중첩 클래스(Outer$Inner)는 바깥 파일로 찾는다. 배포 대상 커밋의 트리에서 조회
source_of() {
  local path=${1%%\$*}
  git ls-tree -r --name-only "$ref" | grep -E "(^|/)src/main/java/${path//.//}\.java$" | sed -n 1p || true   # head는 pipefail에서 SIGPIPE로 실패할 수 있다
}

# 메서드 바로 위에 @DurableEventListener가 붙어 있는지 — 앞 메서드의 애너테이션과 섞이지 않게 닫는 중괄호와 다른 리스너 애너테이션에서 초기화한다
is_durable() {
  awk -v method="$1" '
    /^[[:space:]]*@DurableEventListener/ { durable = 1 }
    $0 ~ "[[:space:]]" method "[[:space:]]*\\(" && durable { found = 1 }
    /^[[:space:]]*(}|@TransactionalEventListener)/ { durable = 0 }
    END { exit !found }'
}

# 애너테이션이 없던 옛 커밋(롤백 대상)은 모든 리스너가 row를 남기므로 이 검사를 건너뛴다
durable_only=$(git ls-tree -r --name-only "$ref" | grep -E '(^|/)DurableEventListener\.java$' || true)

orphans=0
while IFS='|' read -r event_type listener_id; do
  [ -n "${event_type:-}" ] || continue
  missing=""
  [ -n "$(source_of "$event_type")" ] || missing="이벤트 ${event_type}"
  if [ -n "${listener_id:-}" ]; then
    target=${listener_id%%(*}              # com.kista.x.Listener.method
    listener=${target%.*} method=${target##*.}
    file=$(source_of "$listener")
    if [ -z "$file" ]; then
      missing="${missing:+$missing, }리스너 ${listener}"
    # grep -q를 파이프 끝에 두면 pipefail에서 git show가 SIGPIPE로 실패해 오판한다 — here-string으로
    elif source=$(git show "${ref}:${file}"); ! grep -Eq "[[:space:]]${method}[[:space:]]*\(" <<<"$source"; then
      missing="${missing:+$missing, }리스너 메서드 ${listener}.${method}"
    elif [ -n "$durable_only" ] && ! is_durable "$method" <<<"$source"; then
      missing="${missing:+$missing, }재시도하지 않는 리스너 ${listener}.${method}"
    fi
  fi
  if [ -n "$missing" ]; then
    echo "미완료 EPR 고아 예정: ${missing} (event_type=${event_type}, listener_id=${listener_id})"
    orphans=1
  fi
done

exit "$orphans"

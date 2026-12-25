## 가계부 입력·표시 규칙 (`com.kista.api.finance`)

### 입력 검증
- 요청 검증(자산·거래·예산은 Command, 계좌·카테고리는 Request)은 DB 컬럼 길이와 같게 둔다. 카테고리명·계좌명의 앞뒤 공백은 커맨드 생성자 한 곳에서 뗀다
- 금액은 0 이상(예산은 0 초과) `FinanceAmount.MAX`(999,999,999,999) 이하 — DB CHECK `finance_*_amount_max_check`와 같은 값. 날짜는 `@LedgerDate`(1900-01-01~2100-12-31)
- 예산 배정액·소계는 `Math.multiplyExact`·`addExact`로 넘침을 막는다
- 남은 DB 제약 위반은 공용 매핑 없이 500 + 오류 보고다(`decisions.md`)

### 계좌번호 중복
- 범위는 장부다 — 개인 장부 `(user_id, account_no_hash)`, 그룹 장부 `(group_id, account_no_hash)` 부분 유니크. 다른 사용자·다른 장부의 같은 번호는 허용한다(공동 계좌를 각자 등록)
- 등록·수정·복구는 그 계좌의 장부, 공유 전환은 그룹 장부, 해제는 소유자 개인 장부로 검사한다. 경쟁으로 남은 위반도 `DuplicateAccountNoException`(409). 문구에 계좌번호를 싣지 않는다

### 계좌번호 노출
- 화면 표시는 `accountNoMasked`, 전체 번호는 단건 `GET /api/finance/accounts/{id}`로 받는다. 단건 권한은 수정과 같다(내 개인 계좌 또는 현재 그룹 공유 계좌)
- 전체 번호 `accountNo`는 단건·쓰기 응답에만 싣고 목록은 null이다(`FinanceAccountResponse.forList`). PUT에서 `accountNo`를 생략하면 번호가 지워지므로 수정 화면은 목록 값이 아니라 단건 조회 값으로 채운다

### 일괄 등록
- 항목은 단건 등록과 같은 Command를 그대로 쓴다. 요청 검증에 걸리면 전체 400, 그 뒤는 항목마다 독립 처리한다
- 실패는 `FailedItem(kind, index, code, message)`로 모은다. 마감·권한·검증은 도메인 문구, 없음(`NOT_FOUND`)과 그 밖(`FAILED`, `log.error`)은 고정 문구라 SQL·테이블명·UUID가 응답에 실리지 않는다
- 응답은 하위 호환 `failures`(문구 목록)와 `failedItems`를 함께 준다. 코드·종류 enum은 메타 `financeBulkFailureCodes`·`financeBulkItemKinds`
- 멱등 키는 두지 않는다 — 같은 대상 월 재확정은 ui가 막는다

### 자산 기록 표시·CSV
- 목록·CSV·쓰기 응답·일괄 등록 미리보기의 카테고리 경로·계좌 보강은 `AssetSnapshotQueryService.views` 한 곳. 행마다 조회하지 않는다. 삭제된 계좌도 이름을 보인다
- 일괄 등록 미리보기는 삭제되거나 공유가 해제된 카테고리의 거래를 넣지 않고 `excludedTransactionCount`로 뺀 건수를 알린다(새 기록에 쓸 수 없는 카테고리)
- 거래 CSV 파일명은 `finance-transactions[-유형 소문자][-시작일~종료일].csv`(없는 경계는 비움), 자산은 `finance-asset-snapshots-{yyyy-MM}.csv`

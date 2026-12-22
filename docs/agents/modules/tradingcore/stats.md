## com.kista.tradingcore.stats

- trading의 공개 계약만 읽는 단방향 소비자다 — trading은 stats를 모른다 (가드: `ModulithArchitectureTest`)
- 입력 조회 `CycleLedgerLoader`, 결과 캐시 `StatsResultCache`. 곡선·지수는 `DailyCycleBook`과 유효 사이클 규칙 `EffectiveCycleRule` 하나를 공유한다(시작일이 지난 사이클, 스냅샷 전엔 앞 사이클 값 이월). 종료 뒤 처리만 계산별
- 원금·`openAmount` 정의 → `docs/agents/modules/tradingcore/trading-formulas.md` "통계 원금". 유지 결정 → `docs/agents/decisions.md` "stats 정책"·"stats 평가액 계산 2종 유지"

### 평가액 계산 2종의 용도 차이
`CyclePosition` 메서드 둘은 목적이 달라 의도적으로 둘이다.
- 투자지수(TWR): `totalAssetAtCloseOrNull()` — 보유분이 있는데 종가가 없으면 null, 그날 평가를 건너뛴다(원가 섞임 방지, 반올림 없음)
- summary 미실현·equity-curve·사이클 성과: `totalAssetWithAvgPriceFallback()` — 종가→평단가→0으로 항상 값(scale=2)
- 그래서 같은 날 같은 포지션이라도 종가가 없으면 두 화면 값이 다를 수 있다

### 원금·통화
- summary/equity-curve/cycles/투자지수는 DCA를 포함한다. 원금 = 사이클 개장 평가(`openAmount`) + 추가·인출 이력 합계, 자산 = 예수금 + 보유 평가액. 매매 계약 `startAmount`는 원금과 정의가 달라 쓰지 않는다
- 원금은 이력으로 날짜별 복원한다(`CapitalLedgerTimeline.restore`) — 추가·인출 전 날짜의 원금·자산이 소급 변경되지 않는다
- 통화가 섞이는 합산 경로(summary·equity-curve·PORTFOLIO 투자지수)는 요청 `?currency=`(기본 USD)와 같은 통화의 계좌만 합산한다(환산 없음, 캐시 키에 통화 포함). 사이클 성과 목록·STRATEGY 스코프는 단일 통화라 필터가 없다

### equity-curve 사이클 교체 체인 보정
- 같은 전략에서 사이클이 교체되면(INFINITE·PRIVACY 자동 시작·VR 롤오버) 곡선은 최신 사이클만 합산하되 앞선 종료 사이클의 손익을 보정으로 유지한다(공식은 `EquityCurveService` 주석)
- surplus의 후속 사이클 시작금액은 `openAmount`라 회전 뒤 추가·인출이 과거 곡선을 움직이지 않는다
- 후속 없이 끝난 전략은 종료 다음 날부터 자산에서 빠지지만 체인 전체 손익을 원금에서 계속 빼 둔다 — 곡선 마지막 손익 = 같은 범위 summary 총손익(KRW는 점마다 따로 반올림해 최대 1원 차이). 그래서 끝난 전략만 남은 사용자는 원금선이 음수일 수 있다

### summary 실현손익 정의
- 종료 사이클 + 진행 중 사이클의 매도 확정분(INFINITE 쿼터매도·PRIVACY 매도·DCA SELL)을 합산한다. 진행 중 사이클은 스냅샷이 있으면 `openBasisRealized`, 없으면 0
- 원가 기준은 사이클 개장 시가다 — 등록 전 이익은 실현에 섞이지 않는다
- 같은 전략의 사이클은 생성순으로 이어 잰다. 보유를 넘기고 끝난 사이클(VR 롤오버·재설정)이 실현으로 잡지 않은 몫(승계 평가익 = 구간 손익 + 넘겨받은 몫 − 실현)은 다음 사이클로 넘기고, 다음 사이클은 (개장 평가 − 승계 평가익)을 원가로 써서 승계분을 팔 때 실현으로 옮긴다. 보유 0으로 끝나면 end − 원금 + 승계 평가익. 진행 중인데 스냅샷이 없으면 승계분은 미실현에 남는다 (2026-12-20)
- 마지막 holdings 0이면 end − 원금(+ 승계 평가익). holdings > 0(VR 롤오버·재설정 승계분)이면 개장 프리미엄 D(= 개장 평가 − 개장 장부가)를 평균원가법대로 매도 비율만큼 줄이며 스냅샷을 재생하고, 실현 = 마지막 장부가 + 남은 D − 개장 평가 − 이력 합계. 같은 날 매수·매도가 함께 체결되면 순증감으로 근사한다
- 미실현 = 총손익 − 실현이라 합계가 보존된다. 평균 수익률·사이클 성과 목록은 구간 손익 `periodPnl()`(end − 원금) 기준이고 진행 중 사이클의 실현은 넣지 않는다

### 응답 범위
- 요약 타입별 행은 사이클 수·평균 수익률·평균 소요일·실현·미실현만 싣는다(승률·타입 설명은 화면이 쓰지 않아 뺐다, 라벨은 `/api/meta`). 평균 소요일은 종료일이 시작예정일보다 앞선 사이클을 0일로 센다
- 사이클 성과 행은 손익·수익률과 금액 단위인 계좌 통화(`currency`)를 싣는다. 원금·종료 금액·경과일·종료 여부는 화면이 쓰지 않아 뺐다(종료 여부는 `endDate`로 안다)

### 평균 수익률 정의
종료 사이클별 단순수익률(`periodPnl() / principal()`, 원금 0 이하 제외)의 단순평균이다. 기간·금액 가중이 없고, 분모가 개장 평가 + 사이클 중 추가·인출 전체라 후반 추가금이 수익률을 희석한다. VR은 롤오버 주기 구간을 사이클 하나로 센다. 정의는 바꾸지 않고 kista-ui 보조문구로 알린다.

### 백테스트
- 엔진은 운영 규칙(원장 예산 `StrategyLedgerBudget.fit`, 가격 캡 `capBuyOrders`, 사이클 교체 `CycleRestartPolicy`(자동 시작·재투자 비율), PRIVACY 세션별 배수, VR 등록 정책 허용값)을 따른다 — 운영 규칙을 바꾸면 백테스트도 함께 본다
- 한계: 분할 이전 시작일에 그 시절 원가격으로 `initialAvgPrice`·`vrInitialValue`를 넣으면 분할 수정 시리즈와 어긋난다. 수수료·세금·환전·배당은 미반영(고정 경고 문구로 고지)
- DCA는 전용 `POST /api/backtest/dca`(`DcaBacktestService` → `BacktestEngine.runDca`)다. GET `/api/backtest`로 보내면 400. 결정과 범위 → `decisions.md` "DCA 백테스트"
  - 시작일 직전 세션 캔들로 첫 회차를 계획하고(계획 전용), 종료일 뒤 일봉·시장 캘린더로 월말 등 실행일을 판정한다
  - 지표 창은 운영과 같은 250봉. 배당 수정 종가 × SPLIT(D) ÷ ALL(D)로 맞추고 마지막 값(캡 기준가)은 분할 수정 종가 그대로다. 매수 기준가의 현재가는 MOO면 그 세션 시가, MOC는 없음(전일 종가)이다
  - 공포탐욕은 루트 market이 `FearGreedHistoryPort`(stats "port")를 구현한다(포트 역전). 계획일 D에 [D 장 마감, 다음 세션 22:00 KST] 마지막 값을 붙이고(`FearGreedSessions` — 운영 개장 배치는 06 T3부터 개장 시각에 판정하지만 백테스트 기준은 22:00 유지), 없으면 그 회차는 DATA_UNAVAILABLE
  - 요약 지수는 전 전략 공통 연쇄 시간가중(`BacktestSummaries.investmentIndices`) — 시드 0에서 입금으로 시작하거나 자산 0 뒤 적립해도 정의된다. 응답 `dca` 블록에 원금 대비 수익률·입금(캡가 부족분 충전 포함)·남은 현금·평균 매입 단가·회차·사유별 건너뜀·규칙별 집계를 싣는다

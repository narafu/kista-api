package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.persistence.BaseAuditEntity;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.UuidGenerator;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "stock_split", schema = "trading_ref")
@Getter
@Setter(AccessLevel.PACKAGE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class StockSplitEntity extends BaseAuditEntity {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7) // 시간순 UUID v7
    @Column(columnDefinition = "UUID")
    private UUID id; // PK

    @Enumerated(EnumType.STRING)
    @Column(name = "ticker", nullable = false, length = 20)
    private StrategyTicker ticker; // 종목

    @Column(name = "ex_date", nullable = false)
    private LocalDate exDate; // 분할 적용일

    @Column(name = "from_quantity", precision = 12, scale = 4)
    private BigDecimal fromQuantity; // 분할 전 주식 수 (미확인이면 null)

    @Column(name = "to_quantity", precision = 12, scale = 4)
    private BigDecimal toQuantity; // 분할 후 주식 수 (미확인이면 null)

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 20)
    private StockSplitSource source; // 감지 경로

    @Column(name = "external_id", length = 64)
    private String externalId; // 외부 공시 식별자

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private StockSplitStatus status; // 처리 상태

    @Column(name = "decided_by", columnDefinition = "UUID")
    private UUID decidedBy; // 등록·해제를 결정한 관리자
}

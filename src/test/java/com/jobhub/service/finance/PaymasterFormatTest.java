package com.jobhub.service.finance;

import com.jobhub.service.finance.PaymasterFormat.Texts;
import com.jobhub.service.finance.PaymasterFormat.Transfer;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.*;

class PaymasterFormatTest {
    final Texts texts = new Texts("BTHERE PAYOUT", "bthere withdrawal", "784001", "CONSULTANCY FEES LEGAL CHARGES AND SALARIES");

    @Test void intrabankLineHasSixFieldsAndDomesticEleven() {
        var intra = new Transfer(1L, true, "8220021514", new BigDecimal("236092.25"), null, "A SILVA", "WD1");
        var dom = new Transfer(2L, false, "100153706409", new BigDecimal("219525.6"), "BSAMLKLX001", "C.D. de-Silva", "WD2");
        assertThat(PaymasterFormat.line(intra, texts)).isEqualTo(
                "8220021514|236,092.25|BTHERE PAYOUT|BTHERE WITHDRAWAL|784001|CONSULTANCY FEES LEGAL CHARGES AND SALARIES");
        assertThat(PaymasterFormat.line(dom, texts)).isEqualTo(
                "100153706409|219,525.60|BSAMLKLX001|BTHERE PAYOUT|BTHERE WITHDRAWAL|C D DE SILVA|WD2|784001|"
                        + "CONSULTANCY FEES LEGAL CHARGES AND SALARIES|NRM|SHA");
    }

    @Test void renderUsesCrlfAfterEveryLineWithNoBom() {
        var t = new Transfer(1L, true, "1234", new BigDecimal("1.00"), null, "A", "WD1");
        byte[] bytes = PaymasterFormat.render(List.of(t, t), texts);
        String text = new String(bytes, PaymasterFormat.CP1252);
        assertThat(text).endsWith("\r\n").doesNotStartWith("﻿");
        assertThat(text.split("\r\n")).hasSize(2);
        assertThat(PaymasterFormat.sha256(bytes)).hasSize(64);
    }

    @Test void splitFillsInOrderAndTheLimitIsInclusive() {
        Function<BigDecimal, BigDecimal> id = a -> a;
        var max = new BigDecimal("10000000.00");
        var parts = PaymasterFormat.split(List.of(new BigDecimal("6000000"), new BigDecimal("4000000"),
                new BigDecimal("1"), new BigDecimal("9999999"), new BigDecimal("2")), id, max);
        assertThat(parts).hasSize(3);
        assertThat(parts.get(0)).hasSize(2);
        assertThat(parts.get(1)).hasSize(2);
        assertThat(parts.get(2)).hasSize(1);
        assertThatThrownBy(() -> PaymasterFormat.split(List.of(new BigDecimal("10000000.01")), id, max))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void beneficiaryNameKeepsOnlyLettersDigitsAndSingleSpaces() {
        assertThat(PaymasterFormat.beneficiaryName("P.K.L.S.Dayananda")).isEqualTo("P K L S DAYANANDA");
        assertThat(PaymasterFormat.beneficiaryName("R. M. J. M. Rathnayaka")).isEqualTo("R M J M RATHNAYAKA");
        assertThat(PaymasterFormat.beneficiaryName(" O'Neil ")).isEqualTo("O NEIL");
        assertThat(PaymasterFormat.beneficiaryName("...")).isEmpty();
    }

    @Test void fileNameAndSafeText() {
        assertThat(PaymasterFormat.fileName("BTHERE Payout", LocalDate.of(2026, 12, 10), 7, 2))
                .isEqualTo("BTHERE Payout -10Dec26-7-2.txt");
        assertThat(PaymasterFormat.safeText("K. Perera")).isTrue();
        assertThat(PaymasterFormat.safeText("A|B")).isFalse();
        assertThat(PaymasterFormat.safeText("කමල්")).isFalse();
        assertThat(PaymasterFormat.safeText(" ")).isFalse();
    }
}

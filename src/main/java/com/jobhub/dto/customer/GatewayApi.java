package com.jobhub.dto.customer;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
public final class GatewayApi {
    private GatewayApi() {}
    public record Settings(WalletApi.Capabilities capabilities,String provider,boolean testMode) {}
    /**
     * usableForWithdrawals is true only for a verified bank method while withdrawals are enabled. bankAccount is set
     * only for real (BANK_TRANSFER) bank accounts and never contains the full account number.
     */
    public record Method(Long methodId,String type,String displayLabel,String brand,String status,
                         boolean usableForWithdrawals,BankAccountApi.Summary bankAccount) {
        public Method(Long methodId,String type,String displayLabel,String brand,String status) {
            this(methodId,type,displayLabel,brand,status,false,null);
        }
    }
    public record Intent(Long intentId,String purpose,String currencyCode,
                         BigDecimal amount,Long jobId,Long methodId,String status) {}
    public record Event(@NotBlank @Pattern(regexp="SUCCESS|FAILURE|PENDING|REFUND") String outcome) {}
}


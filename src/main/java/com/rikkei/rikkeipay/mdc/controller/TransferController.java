package com.rikkei.rikkeipay.mdc.controller;

import com.rikkei.rikkeipay.mdc.service.TransferService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/mdc-transfers")
public class TransferController {

    private static final Logger log = LoggerFactory.getLogger(TransferController.class);

    private final TransferService transferService;

    public TransferController(TransferService transferService) {
        this.transferService = transferService;
    }

    @PostMapping("/process")
    public ResponseEntity<Map<String, Object>> processTransfer(@RequestBody Map<String, Object> request) {
        String user = (String) request.getOrDefault("user", "Nguyen Van A");
        String toAccount = (String) request.getOrDefault("toAccount", "1903456789");
        Number amount = (Number) request.getOrDefault("amount", 500000);

        String currentTraceId = MDC.get("trace_id");
        log.info("[TransferController] Tiếp nhận yêu cầu chuyển tiền từ User [{}] sang TK [{}] với số tiền: {} VND (TraceId: {})",
                user, toAccount, amount, currentTraceId);

        String txnResult = transferService.executeTransfer(user, toAccount, amount.doubleValue());

        log.info("[TransferController] Phản hồi kết quả thành công cho Client: [{}]", txnResult);

        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "transactionCode", txnResult,
                "traceId", currentTraceId != null ? currentTraceId : "NO_TRACE",
                "message", "Chuyển tiền thành công!"
        ));
    }
}

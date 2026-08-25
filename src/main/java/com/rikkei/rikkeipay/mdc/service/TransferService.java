package com.rikkei.rikkeipay.mdc.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class TransferService {

    private static final Logger log = LoggerFactory.getLogger(TransferService.class);

    public String executeTransfer(String user, String toAccount, double amount) {
        log.info("[TransferService] Bắt đầu kiểm tra hạn mức và số dư khả dụng của khách hàng [{}]", user);

        // Giả lập logic kiểm tra
        if (amount <= 0) {
            log.error("[TransferService] Giao dịch thất bại do số tiền chuyển không hợp lệ: {}", amount);
            throw new IllegalArgumentException("Số tiền chuyển khoản phải lớn hơn 0");
        }

        log.info("[TransferService] Trích nợ tài khoản nguồn thành công. Thực hiện ghi có vào TK đích: [{}]", toAccount);
        log.info("[TransferService] Giao dịch chuyển tiền {} VND từ [{}] sang [{}] đã HOÀN TẤT thành công.", amount, user, toAccount);

        return "TXN-SUCCESS-" + System.currentTimeMillis();
    }
}

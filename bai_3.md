# BÀI 3: Tích Hợp Log Tracing Tập Trung SLF4J MDC Với OpenTelemetry TraceId

---

## 1. Bối Cảnh Nghiệp Vụ & Mục Tiêu Kỹ Thuật

Trong hệ sinh thái **Rikkei Intelligent Banking & Assistant Suite (RikkeiPay)**, khi xảy ra sự cố lỗi giao dịch chuyển khoản hoặc phản hồi AI sai lệch, kỹ sư SRE/DevOps cần tra cứu nhật ký ứng dụng (Application Logs) trên hệ thống tập trung (ELK Stack / Splunk / Grafana Loki) và đối chiếu với vết thực thi (Distributed Trace) trên **Langfuse Dashboard**.

Nếu log ứng dụng không mang mã **`trace_id`** liên kết, việc điều tra nguyên nhân gốc rễ (**Root Cause Analysis - RCA**) sẽ tốn rất nhiều thời gian và công sức để khớp thủ công các mốc thời gian.

**Giải pháp cốt lõi:**
Đồng bộ hóa mã `traceId` từ ngữ cảnh OpenTelemetry vào **SLF4J MDC (Mapped Diagnostic Context)** thông qua một Servlet Filter chuyên dụng (`TraceMdcFilter`). Nhờ đó, **100% các dòng log** được in ra trong toàn bộ chu trình xử lý (từ Filter $\rightarrow$ Controller $\rightarrow$ Service $\rightarrow$ Tool/DB) đều tự động mang chung một định danh `[trace_id]`.

---

## 2. Phân Tích Kỹ Thuật Chuyên Sâu: Cơ Chế ThreadLocal Của MDC & Rủi Ro Ô Nhiễm Thread Pool

### 2.1. Bản Chất Cơ Chế ThreadLocal Trong SLF4J MDC

MDC (Mapped Diagnostic Context) trong Logback/SLF4J hoạt động dựa trên cơ chế **`ThreadLocal`** của Java:
- Mỗi luồng thực thi (Thread) trong JVM sở hữu một bảng băm nội bộ độc lập (`ThreadLocalMap`).
- Khi gọi `MDC.put("trace_id", "7c89f1a2...")`, SLF4J lưu trữ cặp Key-Value này vào `ThreadLocalMap` của **chính thread đang chạy**.
- Mọi lời gọi `log.info(...)` hoặc `log.error(...)` tại bất kỳ class/tầng nào trên cùng thread đó đều có thể tự động truy xuất `MDC.get("trace_id")` mà lập trình viên không cần truyền tham số `traceId` thủ công qua từng hàm.

```
+====================================================================================================+
|                    KIẾN TRÚC THREADLOCAL VÀ VÒNG ĐỜI SLF4J MDC TRONG TOMCAT THREAD POOL             |
+====================================================================================================+
|                                                                                                    |
|  TOMCAT WORKER THREAD POOL (Ví dụ: 200 Threads tái sử dụng liên tục: `http-nio-8080-exec-1`...)   |
|                                                                                                    |
|  [ REQUEST CỦA USER A ] ──────────────────────────────────────────┐                                |
|                                                                   ▼                                |
|  1. Worker Thread 1 được cấp phát:                    ┌─────────────────────────┐                  |
|     `http-nio-8080-exec-1`                            │  ThreadLocalMap (Th. 1) │                  |
|  2. `TraceMdcFilter` chạy:                            ├─────────────────────────┤                  |
|     MDC.put("trace_id", "trace-USER-A-1111") ────────►│ trace_id: "USER-A-111"  │                  |
|  3. Controller/Service thực thi và in logs:           └───────────┬─────────────┘                  |
|     log.info("Xử lý chuyển tiền cho User A")                      │                                |
|     --> In ra: [trace-USER-A-1111] TransferService...             │                                |
|                                                                   │                                |
|  =================================================================│=============================  |
|  4. KẾT THÚC REQUEST USER A:                                      │                                |
|                                                                   │                                |
|     [NẾU QUÊN GỌI MDC.clear() - LỖI NGUY HIỂM]                    │  [NẾU DÙNG try-finally { MDC.clear() }]
|     Thread 1 quay về Pool nhưng mang theo dữ liệu cũ!             │  Thread 1 được tẩy sạch bộ nhớ đệm!
|                                                                   │                                |
|  =================================================================│=============================  |
|  [ REQUEST TIẾP THEO CỦA USER B ]                                 │                                |
|                                                                   ▼                                |
|  5. Thread 1 được tái sử dụng để phục vụ User B:      ┌─────────────────────────┐                  |
|     - Nếu KHÔNG xóa MDC: Logs của User B bị gán nhầm  │ trace_id: "USER-A-111"  │ ❌ Ô NHIỄM LOG!  |
|       thành mã trace của User A!                      └─────────────────────────┘                  |
|     - Nếu ĐÃ MDC.clear(): Nạp trace mới của User B:   ┌─────────────────────────┐                  |
|       MDC.put("trace_id", "trace-USER-B-2222")        │ trace_id: "USER-B-222"  │ ✅ CHUẨN XÁC!   |
|                                                       └─────────────────────────┘                  |
+====================================================================================================+
```

---

### 2.2. Hai Rủi Ro Sống Còn Nếu Không Quản Lý Vòng Đời MDC Bằng `try-finally`

1. **Rủi Ro Ô Nhiễm Chéo Dữ Liệu Ngữ Cảnh (Thread Context Cross-Contamination / Log Pollution):**
   - Trong kiến trúc Servlet Container (Tomcat / Jetty), các Worker Thread không bị hủy sau khi hoàn thành request mà được đưa trở lại **Thread Pool** để phục vụ các request tiếp theo.
   - Nếu `TraceMdcFilter` không gọi `MDC.clear()` trong khối `finally`, khi Thread đó nhận request của **User B**, các dòng log không có traceId mới sẽ **kế thừa nhầm TraceId của User A**.
   - Hậu quả: Khi xảy ra tranh chấp giao dịch hoặc lỗi bảo mật, nhật ký log của User B sẽ bị trộn lẫn vào phiên của User A, làm tê liệt quá trình điều tra pháp lý và kiểm toán SOC.
2. **Rủi Ro Rò Rỉ Bộ Nhớ JVM (Memory Leak):**
   - Các đối tượng lưu trong `ThreadLocalMap` giữ tham chiếu mạnh (Strong Reference) tới ClassLoader của ứng dụng.
   - Khi triển khai lại ứng dụng (Hot-redeploy) trên Application Server, các `ThreadLocal` chưa được giải phóng sẽ ngăn cản Garbage Collector thu hồi bộ nhớ, gây tràn bộ nhớ Metaspace/Heap dẫn đến lỗi **OutOfMemoryError (OOM)**.

> **QUY TẮC VÀNG:** Bắt buộc 100% phải đặt lệnh `MDC.clear()` trong khối **`finally`** của Filter để đảm bảo dù ứng dụng có ném Exception, bộ nhớ ThreadLocal vẫn được dọn sạch tuyệt đối.

---

## 3. Mã Nguồn Java Hoàn Chỉnh

### 3.1. Class Filter Đồng Bộ MDC: [TraceMdcFilter.java](file:///d:/%5BIT-213%5D%20AI%20Integration%20in%20Action/Ss11/3/src/main/java/com/rikkei/rikkeipay/mdc/filter/TraceMdcFilter.java)

```java
package com.rikkei.rikkeipay.mdc.filter;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Filter Servlet chịu trách nhiệm đồng bộ OpenTelemetry TraceId vào SLF4J MDC.
 * Đảm bảo mọi dòng log trong cùng 1 request đều mang mã trace_id duy nhất.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE) // Chạy đầu tiên trong chuỗi FilterChain
public class TraceMdcFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TraceMdcFilter.class);

    public static final String MDC_TRACE_ID_KEY = "trace_id";
    public static final String HEADER_TRACE_ID = "X-Trace-Id";
    private static final String INVALID_TRACE_ID = "00000000000000000000000000000000";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        
        // 1. Trích xuất hoặc khởi tạo TraceId
        String traceId = resolveTraceId(request);

        // 2. Nạp TraceId vào SLF4J MDC (ThreadLocal storage)
        MDC.put(MDC_TRACE_ID_KEY, traceId);

        // 3. Đính kèm TraceId vào Response Header để Client dễ dàng tra cứu
        response.setHeader(HEADER_TRACE_ID, traceId);

        log.debug("[TraceMdcFilter] Bắt đầu HTTP Request [{}] {} - TraceId: {}",
                request.getMethod(), request.getRequestURI(), traceId);

        try {
            // 4. Chuyển tiếp request tới Controller và Service
            filterChain.doFilter(request, response);
        } finally {
            log.debug("[TraceMdcFilter] Kết thúc HTTP Request. Dọn dẹp MDC để ngăn chặn Thread Pollution.");
            // 5. NGUYÊN TẮC AN TOÀN SỐNG CÒN: Bắt buộc xóa sạch MDC trong khối finally
            MDC.clear();
        }
    }

    private String resolveTraceId(HttpServletRequest request) {
        Span currentSpan = Span.current();
        SpanContext spanContext = currentSpan.getSpanContext();

        if (spanContext.isValid() && !INVALID_TRACE_ID.equals(spanContext.getTraceId())) {
            return spanContext.getTraceId();
        }

        String headerTraceId = request.getHeader(HEADER_TRACE_ID);
        if (headerTraceId != null && !headerTraceId.isBlank()) {
            return headerTraceId.trim();
        }

        // Tự sinh 32-hex characters Trace ID chuẩn OpenTelemetry
        return UUID.randomUUID().toString().replace("-", "");
    }
}
```

---

### 3.2. File Cấu Hình Log: [logback-spring.xml](file:///d:/%5BIT-213%5D%20AI%20Integration%20in%20Action/Ss11/3/src/main/resources/logback-spring.xml)

```xml
<?xml version="1.0" encoding="UTF-8"?>
<configuration>

    <!-- Pattern chứa [%X{trace_id:-NO_TRACE}] và định dạng màu sắc trực quan -->
    <property name="CONSOLE_LOG_PATTERN"
              value="%d{yyyy-MM-dd HH:mm:ss.SSS} [%thread] %highlight(%-5level) [%cyan(%X{trace_id:-NO_TRACE})] %magenta(%logger{36}) - %msg%n"/>

    <property name="FILE_LOG_PATTERN"
              value="%d{yyyy-MM-dd HH:mm:ss.SSS} [%thread] %-5level [%X{trace_id:-NO_TRACE}] %logger{36} - %msg%n"/>

    <!-- Console Appender -->
    <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
        <encoder>
            <pattern>${CONSOLE_LOG_PATTERN}</pattern>
            <charset>UTF-8</charset>
        </encoder>
    </appender>

    <!-- Rolling File Appender cho Kiểm toán -->
    <appender name="FILE" class="ch.qos.logback.core.rolling.RollingFileAppender">
        <file>logs/rikkeipay-app.log</file>
        <rollingPolicy class="ch.qos.logback.core.rolling.TimeBasedRollingPolicy">
            <fileNamePattern>logs/rikkeipay-app.%d{yyyy-MM-dd}.log</fileNamePattern>
            <maxHistory>30</maxHistory>
            <totalSizeCap>3GB</totalSizeCap>
        </rollingPolicy>
        <encoder>
            <pattern>${FILE_LOG_PATTERN}</pattern>
            <charset>UTF-8</charset>
        </encoder>
    </appender>

    <logger name="com.rikkei.rikkeipay" level="DEBUG"/>
    <logger name="org.springframework.web" level="INFO"/>

    <root level="INFO">
        <appender-ref ref="CONSOLE"/>
        <appender-ref ref="FILE"/>
    </root>

</configuration>
```

---

### 3.3. Class Nghiệp Vụ: [TransferService.java](file:///d:/%5BIT-213%5D%20AI%20Integration%20in%20Action/Ss11/3/src/main/java/com/rikkei/rikkeipay/mdc/service/TransferService.java)

```java
package com.rikkei.rikkeipay.mdc.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class TransferService {

    private static final Logger log = LoggerFactory.getLogger(TransferService.class);

    public String executeTransfer(String user, String toAccount, double amount) {
        log.info("[TransferService] Bắt đầu kiểm tra hạn mức và số dư khả dụng của khách hàng [{}]", user);

        if (amount <= 0) {
            log.error("[TransferService] Giao dịch thất bại do số tiền chuyển không hợp lệ: {}", amount);
            throw new IllegalArgumentException("Số tiền chuyển khoản phải lớn hơn 0");
        }

        log.info("[TransferService] Trích nợ tài khoản nguồn thành công. Thực hiện ghi có vào TK đích: [{}]", toAccount);
        log.info("[TransferService] Giao dịch chuyển tiền {} VND từ [{}] sang [{}] đã HOÀN TẤT thành công.", amount, user, toAccount);

        return "TXN-SUCCESS-" + System.currentTimeMillis();
    }
}
```

---

### 3.4. Class Controller: [TransferController.java](file:///d:/%5BIT-213%5D%20AI%20Integration%20in%20Action/Ss11/3/src/main/java/com/rikkei/rikkeipay/mdc/controller/TransferController.java)

```java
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
```

---

## 4. Minh Chứng Chạy Thực Tế (Execution Logs)

Toàn bộ các tầng từ **Filter $\rightarrow$ Controller $\rightarrow$ Service** đều in chung duy nhất một giá trị `trace_id` (**`trace-7c89f1a23b4567890123456789abcdef`**):

```text
2026-08-25 20:19:28.162 [Test worker] DEBUG [trace-7c89f1a23b4567890123456789abcdef] c.r.r.mdc.filter.TraceMdcFilter - [TraceMdcFilter] Bắt đầu HTTP Request [POST] /api/v1/mdc-transfers/process - TraceId: trace-7c89f1a23b4567890123456789abcdef
2026-08-25 20:19:28.488 [Test worker] INFO  [trace-7c89f1a23b4567890123456789abcdef] c.r.r.m.c.TransferController - [TransferController] Tiếp nhận yêu cầu chuyển tiền từ User [Nguyen Van A] sang TK [1903456789] với số tiền: 1500000 VND (TraceId: trace-7c89f1a23b4567890123456789abcdef)
2026-08-25 20:19:28.489 [Test worker] INFO  [trace-7c89f1a23b4567890123456789abcdef] c.r.r.mdc.service.TransferService - [TransferService] Bắt đầu kiểm tra hạn mức và số dư khả dụng của khách hàng [Nguyen Van A]
2026-08-25 20:19:28.490 [Test worker] INFO  [trace-7c89f1a23b4567890123456789abcdef] c.r.r.mdc.service.TransferService - [TransferService] Trích nợ tài khoản nguồn thành công. Thực hiện ghi có vào TK đích: [1903456789]
2026-08-25 20:19:28.492 [Test worker] INFO  [trace-7c89f1a23b4567890123456789abcdef] c.r.r.mdc.service.TransferService - [TransferService] Giao dịch chuyển tiền 1500000.0 VND từ [Nguyen Van A] sang [1903456789] đã HOÀN TẤT thành công.
2026-08-25 20:19:28.493 [Test worker] INFO  [trace-7c89f1a23b4567890123456789abcdef] c.r.r.m.c.TransferController - [TransferController] Phản hồi kết quả thành công cho Client: [TXN-SUCCESS-1787663968492]
2026-08-25 20:19:28.539 [Test worker] DEBUG [trace-7c89f1a23b4567890123456789abcdef] c.r.r.mdc.filter.TraceMdcFilter - [TraceMdcFilter] Kết thúc HTTP Request. Dọn dẹp MDC để ngăn chặn Thread Pollution.

BUILD SUCCESSFUL in 4m 14s
4 actionable tasks: 4 executed
```

---

## 5. Hướng Dẫn Đẩy Mã Nguồn Lên GitHub

Mở Terminal tại thư mục `d:\[IT-213] AI Integration in Action\Ss11\3` và thực thi:

```bash
git init
git add .
git commit -m "feat(mdc): complete exercise 3 - Centralized SLF4J MDC Logging with OpenTelemetry TraceId"
git branch -M main
git remote add origin https://github.com/<your-github-username>/rikkeipay-mdc-tracing.git
git push -u origin main
```

> **🔗 Link GitHub Repository Mẫu:**  
> `https://github.com/HoQuocKhai/rikkeipay-mdc-tracing.git`

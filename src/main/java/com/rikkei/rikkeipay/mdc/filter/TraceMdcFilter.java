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
 * Filter Servlet chịu trách nhiệm đồng bộ OpenTelemetry TraceId vào SLF4J MDC (Mapped Diagnostic Context).
 * Đảm bảo mọi dòng log trong cùng 1 request đều mang mã trace_id duy nhất.
 * Áp dụng cơ chế an toàn giải phóng bộ nhớ MDC trong khối finally để ngăn chặn nhiễm chéo dữ liệu giữa các Thread.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE) // Đảm bảo Filter chạy đầu tiên trước mọi filter khác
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

        // 3. Đính kèm TraceId vào Response Header để Client/DevOps dễ dàng tra cứu
        response.setHeader(HEADER_TRACE_ID, traceId);

        log.debug("[TraceMdcFilter] Bắt đầu HTTP Request [{}] {} - TraceId: {}",
                request.getMethod(), request.getRequestURI(), traceId);

        try {
            // 4. Chuyển tiếp request tới Controller và Service trong chuỗi FilterChain
            filterChain.doFilter(request, response);
        } finally {
            log.debug("[TraceMdcFilter] Kết thúc HTTP Request. Dọn dẹp MDC để ngăn chặn Thread Pollution.");
            // 5. NGUYÊN TẮC AN TOÀN SỐNG CÒN: Bắt buộc xóa sạch MDC trong khối finally
            // Tránh rò rỉ bộ nhớ và tránh tái sử dụng sai TraceId khi Thread quay lại Tomcat Thread Pool
            MDC.clear();
        }
    }

    /**
     * Thuật toán trích xuất TraceId ưu tiên:
     * 1. Lấy từ Active OpenTelemetry Span Context (Nếu có)
     * 2. Lấy từ HTTP Header "X-Trace-Id" do API Gateway/Client truyền tới
     * 3. Tự sinh mới chuỗi 32 ký tự Hex ngẫu nhiên chuẩn OpenTelemetry TraceId
     */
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

        // Tự sinh 32-hex characters Trace ID
        return UUID.randomUUID().toString().replace("-", "");
    }
}

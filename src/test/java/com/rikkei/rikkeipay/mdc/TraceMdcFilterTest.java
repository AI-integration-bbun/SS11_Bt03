package com.rikkei.rikkeipay.mdc;

import com.rikkei.rikkeipay.mdc.filter.TraceMdcFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TraceMdcFilterTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TraceMdcFilter traceMdcFilter;

    @Test
    @DisplayName("Test 1: TraceMdcFilter nạp TraceId vào MDC và dọn dẹp MDC.clear() sau khi hoàn thành")
    void testFilter_PopulatesAndClearsMdc() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/test");
        MockHttpServletResponse response = new MockHttpServletResponse();

        final String[] capturedTraceId = new String[1];

        FilterChain filterChain = (req, res) -> {
            // Khi đang ở trong chuỗi Filter, MDC phải chứa trace_id
            capturedTraceId[0] = MDC.get(TraceMdcFilter.MDC_TRACE_ID_KEY);
            assertNotNull(capturedTraceId[0], "MDC trace_id không được phép null trong quá trình xử lý request");
            assertFalse(capturedTraceId[0].isBlank());
        };

        // Thực thi filter
        traceMdcFilter.doFilter(request, response, filterChain);

        // Sau khi filter hoàn tất, MDC PHẢI ĐƯỢC XÓA SẠCH để ngăn chặn rò rỉ ThreadLocal
        assertNull(MDC.get(TraceMdcFilter.MDC_TRACE_ID_KEY), "MDC trace_id phải được xóa (null) sau khi request kết thúc");
        assertNotNull(response.getHeader(TraceMdcFilter.HEADER_TRACE_ID), "Response Header phải chứa X-Trace-Id");
    }

    @Test
    @DisplayName("Test 2: TraceMdcFilter giữ nguyên giá trị X-Trace-Id nếu được truyền từ Client/Gateway")
    void testFilter_RespectsCustomHeaderTraceId() throws ServletException, IOException {
        String customTraceId = "custom-trace-id-1234567890abcdef";
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/test");
        request.addHeader(TraceMdcFilter.HEADER_TRACE_ID, customTraceId);
        MockHttpServletResponse response = new MockHttpServletResponse();

        FilterChain filterChain = (req, res) -> {
            assertEquals(customTraceId, MDC.get(TraceMdcFilter.MDC_TRACE_ID_KEY));
        };

        traceMdcFilter.doFilter(request, response, filterChain);

        assertEquals(customTraceId, response.getHeader(TraceMdcFilter.HEADER_TRACE_ID));
        assertNull(MDC.get(TraceMdcFilter.MDC_TRACE_ID_KEY));
    }

    @Test
    @DisplayName("Test 3: Gọi API Transfer qua MockMvc - Kiểm tra đồng bộ TraceId xuyên suốt")
    void testTransferApi_WithMockMvc() throws Exception {
        String customTraceId = "trace-7c89f1a23b4567890123456789abcdef";

        mockMvc.perform(post("/api/v1/mdc-transfers/process")
                        .header(TraceMdcFilter.HEADER_TRACE_ID, customTraceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "user": "Nguyen Van A",
                                  "toAccount": "1903456789",
                                  "amount": 1500000
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string(TraceMdcFilter.HEADER_TRACE_ID, customTraceId))
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.traceId").value(customTraceId));
    }
}

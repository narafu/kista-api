package com.kista.api.finance.adapter.in.web;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;

// 가계부 CSV 내보내기 응답 조립 — 열 구성은 각 컨트롤러가 정하고 인코딩·이스케이프는 여기 한 곳이 정한다
final class FinanceCsv {

    // UTF-8 BOM — Excel(한국어 Windows)은 BOM 없는 UTF-8 CSV를 CP949로 열어 한글이 깨진다
    private static final String BOM = "\uFEFF";
    static final MediaType TEXT_CSV = new MediaType("text", "csv", StandardCharsets.UTF_8); // 응답 Content-Type

    private FinanceCsv() {
    }

    // 헤더 + 행을 RFC 4180(CRLF, 필요 시 큰따옴표) 형식으로 직렬화해 첨부 파일 응답으로 감싼다
    static ResponseEntity<byte[]> response(String filename, List<String> header, List<List<?>> rows) {
        StringBuilder sb = new StringBuilder(BOM);
        appendLine(sb, header);
        rows.forEach(row -> appendLine(sb, row));
        return ResponseEntity.ok()
                .contentType(TEXT_CSV)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
                .body(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void appendLine(StringBuilder sb, List<?> cells) {
        sb.append(cells.stream().map(FinanceCsv::cell).collect(Collectors.joining(","))).append("\r\n");
    }

    // 숫자·날짜는 그대로, 문자열은 수식 주입 방지 후 필요하면 따옴표로 감싼다
    static String cell(Object value) {
        if (value == null) {
            return "";
        }
        if (!(value instanceof String text)) {
            return value.toString();
        }
        // 사용자 입력(메모·이름)이 =,+,-,@로 시작하면 Excel이 수식으로 실행한다 — 앞에 '를 붙여 글자로 고정
        String safe = !text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0 ? "'" + text : text;
        boolean quote = safe.contains(",") || safe.contains("\"") || safe.contains("\n") || safe.contains("\r");
        return quote ? "\"" + safe.replace("\"", "\"\"") + "\"" : safe;
    }
}

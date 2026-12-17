package com.batchrunner.core;

/**
 * HTTP 호출 1회(재시도 포함 최종) 결과.
 * 실제로 보낸 요청과 받은 응답 원문을 함께 보관해 "실행 현황" 상세 화면과 detail 로그에 그대로 남긴다.
 * (복구 실행 시 어떤 날짜 파라미터로 호출했는지 사후 확인 가능)
 */
public class ExecutionResult {
    /**
     * 성공 여부 = HTTP 2xx
     *           + (작업에 지정했다면) 성공 판단 문자열 포함
     *           + (설정에서 켰다면) 응답 본문 분석 결과가 실패가 아님 ({@link ResponseAnalyzer})
     */
    public boolean success;
    /**
     * 판정 내용: 왜 성공/실패로 봤는지 한 줄 요약. 화면의 "판정 내용" 열, 로그, CLI 출력에 쓴다.
     * 예) "HTTP 200 · 성공 판정: status=COMPLETED", "HTTP 200 · 실패 판정: result=FAILED", "HTTP 500"
     */
    public String judgement = "";
    /** HTTP 상태 코드. 연결 실패 등으로 응답이 없으면 -1 */
    public int statusCode = -1;
    /** 요청 시작~응답 수신 완료까지 걸린 시간 (마지막 시도 기준) */
    public long elapsedMs;
    /** "POST http://..." 형태 (변수 치환 완료된 실제 URL) */
    public String requestLine = "";
    public String requestHeaders = "";
    public String requestBody = "";
    public String responseHeaders = "";
    public String responseBody = "";
    /** 실패 사유 (성공이면 빈 문자열) */
    public String error = "";
    /** 총 시도 횟수 (1 = 재시도 없음) */
    public int attempts = 1;

    /** 표에 한 줄로 보여줄 요약: 오류가 있으면 오류, 없으면 응답 본문 앞 200자 */
    public String shortMessage() {
        if (!error.isEmpty()) return error;
        String b = responseBody == null ? "" : responseBody.replaceAll("\\s+", " ").trim();
        return b.length() > 200 ? b.substring(0, 200) + "…" : b;
    }

    /** 요청/응답 전체 원문 (상세 화면, detail-yyyyMMdd.log) */
    public String detail() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== REQUEST ===\n").append(requestLine).append('\n');
        if (!requestHeaders.isEmpty()) sb.append(requestHeaders);
        if (!requestBody.isEmpty()) sb.append('\n').append(requestBody).append('\n');
        sb.append("\n=== RESPONSE ===\n");
        sb.append("결과: ").append(success ? "성공" : "실패")
                .append(" / HTTP ").append(statusCode < 0 ? "-" : String.valueOf(statusCode))
                .append(" / ").append(elapsedMs).append("ms")
                .append(attempts > 1 ? " / 시도 " + attempts + "회" : "").append('\n');
        if (!judgement.isEmpty()) sb.append("판정: ").append(judgement).append('\n');
        if (!error.isEmpty() && !judgement.contains(error)) sb.append("오류: ").append(error).append('\n');
        if (!responseHeaders.isEmpty()) sb.append(responseHeaders);
        sb.append('\n').append(responseBody == null ? "" : responseBody);
        return sb.toString();
    }
}

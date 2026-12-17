package com.batchrunner.importer;

import com.batchrunner.model.BatchJob;
import com.batchrunner.model.KeyValue;

import java.util.ArrayList;
import java.util.List;

/**
 * curl 명령을 작업 정의로 변환 (작업 편집 화면의 "cURL 붙여넣기").
 *
 * <p>Postman 요청 화면 오른쪽 {@code </>} (Code) → cURL 을 복사해 붙여넣으면
 * Method, URL, 쿼리 파라미터, 헤더, 본문이 한 번에 채워진다. 브라우저 개발자도구의 "Copy as cURL"도 가능.
 *
 * <p>지원: -X, -H, -d/--data/--data-raw/--data-binary/--data-urlencode, --url, -u(Basic 인증),
 * bash 형식(작은따옴표, 줄 끝 \) 과 Windows cmd 형식(큰따옴표, ^ 이스케이프, 줄 끝 ^) 모두.
 * 본문이 있고 -X 가 없으면 curl 과 마찬가지로 POST 로 간주한다.
 */
public final class CurlParser {

    private CurlParser() { }

    public static BatchJob parse(String command) {
        String cmd = command.replace("\\\r\n", " ").replace("\\\n", " ")   // bash 줄 이어쓰기
                .replace("^\r\n", " ").replace("^\n", " ")                     // cmd 줄 이어쓰기
                .trim();
        List<String> tokens = tokenize(cmd);
        if (tokens.isEmpty() || !tokens.get(0).equalsIgnoreCase("curl")) {
            throw new IllegalArgumentException("curl 명령이 아닙니다.");
        }
        BatchJob job = new BatchJob();
        String method = null;
        String url = null;
        StringBuilder data = new StringBuilder();
        List<KeyValue> headers = new ArrayList<>();
        for (int i = 1; i < tokens.size(); i++) {
            String t = tokens.get(i);
            String next = i + 1 < tokens.size() ? tokens.get(i + 1) : "";
            switch (t) {
                case "-X": case "--request": method = next; i++; break;
                case "-H": case "--header": {
                    int c = next.indexOf(':');
                    if (c > 0) headers.add(new KeyValue(next.substring(0, c).trim(), next.substring(c + 1).trim()));
                    i++;
                    break;
                }
                case "-d": case "--data": case "--data-raw": case "--data-binary": case "--data-ascii": case "--data-urlencode":
                    if (data.length() > 0) data.append('&');
                    data.append(next);
                    i++;
                    break;
                case "--url": url = next; i++; break;
                case "-u": case "--user":
                    headers.add(new KeyValue("Authorization", "Basic " + java.util.Base64.getEncoder()
                            .encodeToString(next.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
                    i++;
                    break;
                case "-o": case "--output": case "-A": case "--user-agent": case "-e": case "--referer":
                case "-b": case "--cookie": case "-m": case "--max-time": case "--connect-timeout":
                    i++;
                    break;
                default:
                    if (!t.startsWith("-") && url == null) url = t;
            }
        }
        if (url == null) throw new IllegalArgumentException("URL을 찾지 못했습니다.");
        if (method == null) method = data.length() > 0 ? "POST" : "GET";
        job.setMethod(method);

        List<KeyValue> params = new ArrayList<>();
        int q = url.indexOf('?');
        if (q >= 0) {
            for (String pair : url.substring(q + 1).split("&")) {
                if (pair.isEmpty()) continue;
                int eq = pair.indexOf('=');
                params.add(eq < 0 ? new KeyValue(urlDecode(pair), "") : new KeyValue(urlDecode(pair.substring(0, eq)), urlDecode(pair.substring(eq + 1))));
            }
            url = url.substring(0, q);
        }
        job.setUrl(url);
        job.setParams(params);
        job.setHeaders(headers);
        job.setBody(data.toString());
        return job;
    }

    private static String urlDecode(String s) {
        try {
            return java.net.URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /**
     * 셸 명령줄을 인자 목록으로 나눈다. 따옴표 안의 공백은 유지하고,
     * 큰따옴표 안의 \" 와 cmd 의 ^" 는 따옴표 문자로 처리한다.
     */
    private static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean has = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else if (c == '\\' && quote == '"' && i + 1 < s.length() && (s.charAt(i + 1) == '"' || s.charAt(i + 1) == '\\')) {
                    cur.append(s.charAt(++i));
                } else if (c == '^' && quote == '"' && i + 1 < s.length() && s.charAt(i + 1) == '"') {
                    cur.append('"'); i++; // cmd 스타일 ^"
                } else {
                    cur.append(c);
                }
                continue;
            }
            if (c == '\'' || c == '"') { quote = c; has = true; continue; }
            if (c == '^' && i + 1 < s.length() && s.charAt(i + 1) == '"') { cur.append('"'); i++; has = true; continue; }
            if (Character.isWhitespace(c)) {
                if (has) { out.add(cur.toString()); cur.setLength(0); has = false; }
                continue;
            }
            cur.append(c);
            has = true;
        }
        if (has) out.add(cur.toString());
        return out;
    }
}

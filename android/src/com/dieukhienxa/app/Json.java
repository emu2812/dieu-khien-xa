package com.dieukhienxa.app;

/** Tiny JSON field extraction/escaping for the flat protocol messages. */
final class Json {
    private Json() { }

    /** Loại tin {"t":"..."}: giao thức luôn đặt t đầu tiên nên đọc thẳng,
     *  khỏi quét tìm khóa trong toàn bộ chuỗi cho mỗi gói chạm/hình. */
    static String type(String json) {
        if (json != null && json.startsWith("{\"t\":\"")) {
            int end = json.indexOf('"', 6);
            if (end > 6) return json.substring(6, end);
        }
        return str(json, "t");
    }

    static String str(String json, String key) {
        String pat = "\"" + key + "\"";
        int i = json.indexOf(pat);
        if (i < 0) return null;
        int colon = json.indexOf(':', i + pat.length());
        if (colon < 0) return null;
        int q = json.indexOf('"', colon);
        if (q < 0) return null;
        StringBuilder sb = new StringBuilder();
        for (int j = q + 1; j < json.length(); j++) {
            char c = json.charAt(j);
            if (c == '\\' && j + 1 < json.length()) {
                char e = json.charAt(++j);
                switch (e) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'u':
                        if (j + 4 < json.length()) {
                            try {
                                sb.append((char) Integer.parseInt(json.substring(j + 1, j + 5), 16));
                                j += 4;
                            } catch (NumberFormatException ex) { sb.append('u'); }
                        }
                        break;
                    default: sb.append(e); break;
                }
            } else if (c == '"') {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    static double num(String json, String key, double def) {
        String pat = "\"" + key + "\"";
        int i = json.indexOf(pat);
        if (i < 0) return def;
        int colon = json.indexOf(':', i + pat.length());
        if (colon < 0) return def;
        int j = colon + 1;
        while (j < json.length() && (json.charAt(j) == ' ')) j++;
        int start = j;
        while (j < json.length() && "-+0123456789.eE".indexOf(json.charAt(j)) >= 0) j++;
        if (start == j) return def;
        try { return Double.parseDouble(json.substring(start, j)); }
        catch (NumberFormatException e) { return def; }
    }

    static boolean bool(String json, String key) {
        String pat = "\"" + key + "\"";
        int i = json.indexOf(pat);
        if (i < 0) return false;
        int colon = json.indexOf(':', i + pat.length());
        if (colon < 0) return false;
        return json.startsWith("true", colon + 1)
                || json.startsWith(" true", colon + 1);
    }

    static String esc(String s) {
        boolean clean = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\' || c < 0x20) { clean = false; break; }
        }
        if (clean) return s;
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }
}

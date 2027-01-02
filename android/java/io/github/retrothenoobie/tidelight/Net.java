package io.github.retrothenoobie.tidelight;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Requests that Tidelight itself makes. Not for the main thread. */
final class Net {
    /** Says only what it is, not which phone asks. */
    static final String AGENT = "Mozilla/5.0 (Linux; Android 10; K) Tidelight";

    private Net() {}

    static final class Answer {
        /** 0 when nobody answered. */
        int status;
        String tag = "";
    }

    /** Fetches a file over https only. `tag` is the mark of the version that is here, or empty. */
    static Answer fetch(String address, String tag, File to, long most) {
        Answer answer = new Answer();
        try {
            for (int hop = 0; hop < 6; hop++) {
                if (!address.startsWith("https://")) return answer;
                HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
                try {
                    connection.setConnectTimeout(20_000);
                    connection.setReadTimeout(30_000);
                    connection.setInstanceFollowRedirects(false);
                    connection.setUseCaches(false);
                    connection.setRequestProperty("User-Agent", AGENT);
                    if (!tag.isEmpty()) connection.setRequestProperty("If-None-Match", tag);
                    int status = connection.getResponseCode();
                    if (status / 100 == 3 && status != 304) {
                        address = new URL(new URL(address), connection.getHeaderField("Location")).toString();
                        continue;
                    }
                    if (status == 200) {
                        try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(to)) {
                            byte[] part = new byte[16384];
                            long size = 0;
                            for (int n; (n = in.read(part)) > 0; ) {
                                size += n;
                                if (size > most) throw new IOException("Too long");
                                out.write(part, 0, n);
                            }
                        }
                        String mark = connection.getHeaderField("ETag");
                        answer.tag = mark == null ? "" : mark;
                    }
                    answer.status = status;
                    return answer;
                } finally {
                    connection.disconnect();
                }
            }
        } catch (IOException | RuntimeException e) {
            answer.status = 0;
        }
        return answer;
    }
}

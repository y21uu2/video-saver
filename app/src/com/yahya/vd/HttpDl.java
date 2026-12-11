package com.yahya.vd;

import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Minimal HttpURLConnection downloader for the extractor. No cookies, no login. */
final class HttpDl extends Downloader {

    @Override
    public Response execute(Request r) throws IOException, ReCaptchaException {
        HttpURLConnection c = (HttpURLConnection) new URL(r.url()).openConnection();
        c.setRequestMethod(r.httpMethod());
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        for (Map.Entry<String, List<String>> e : r.headers().entrySet()) {
            for (String v : e.getValue()) {
                c.setRequestProperty(e.getKey(), v);
            }
        }
        byte[] data = r.dataToSend();
        if (data != null && data.length > 0) {
            c.setDoOutput(true);
            OutputStream o = c.getOutputStream();
            o.write(data);
            o.close();
        }
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String body = is == null ? "" : read(is);
        if (code == 429) {
            throw new ReCaptchaException(r.url(), "reCaptcha");
        }
        return new Response(code, c.getResponseMessage(), c.getHeaderFields(), body, c.getURL().toString());
    }

    private static String read(InputStream is) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) b.write(buf, 0, n);
        is.close();
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }
}

package org.panelweft.generation.provider;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/** Both the parser and the downloader check the original, signed OSS URL without rewriting it. */
public final class BailianImages {
    private static final Pattern RESULT = Pattern.compile(
            "dashscope-[a-z0-9-]{1,53}\\.oss-[a-z]{2}-[a-z]{1,24}(?:-[0-9]{1,2})?\\.aliyuncs\\.com");

    private static final Pattern CREDENTIAL = Pattern.compile("(?i)(?:^|[^a-z0-9])sk-[a-z0-9_-]+");

    private BailianImages() {}

    public static boolean trusted(URI uri) {
        String host = uri.getHost();
        return "https".equalsIgnoreCase(uri.getScheme()) && host != null
                && RESULT.matcher(host.toLowerCase(Locale.ROOT)).matches()
                && (uri.getRawAuthority().equalsIgnoreCase(host)
                    || uri.getRawAuthority().equalsIgnoreCase(host + ":443"))
                && uri.getRawFragment() == null && uri.getRawPath().length() > 1
                && !CREDENTIAL.matcher(uri.getPath() + "?" + uri.getQuery()).find();
    }
}

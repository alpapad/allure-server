package ru.iopump.qa.allure.config;

import io.qameta.allure.ReportGenerationException;
import io.qameta.allure.output.ReportOutput;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.resource.ResourceResolver;
import org.springframework.web.servlet.resource.ResourceResolverChain;
import org.springframework.web.util.UriUtils;
import ru.iopump.qa.allure.service.PathUtil;
import ru.iopump.qa.allure.service.ReportStore;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Maps a request path {@code <uuid>/<entry>} to one entry of the zip file of a report.
 *
 * <p>Rules:
 * <ul>
 *   <li>The handler gives the path still percent-encoded. The resolver decodes it once, and only then tests
 *       it.</li>
 *   <li>The first segment must be a UUID. It is changed to lower case, because the file names are lower case.</li>
 *   <li>An empty entry name means {@code index.html}. Any other name must pass
 *       {@link ReportOutput#checkName(String)}, so {@code ..}, a backslash, a NUL character, an absolute name
 *       and a trailing slash give no result.</li>
 *   <li>The name is used only as an exact key in the zip file. The resolver builds no file path from it.</li>
 *   <li>The resolver never calls the rest of the chain. It gives a result or {@code null}.</li>
 * </ul>
 *
 * <p>The report store is taken lazily, because web tests that do not serve reports have no store bean.
 *
 * <p>Thread safety: the class has no state.
 */
public final class ReportArchiveResolver implements ResourceResolver {

    private static final Pattern UUID_SEGMENT = Pattern.compile(PathUtil.UUID_PATTERN, Pattern.CASE_INSENSITIVE);

    private final ObjectProvider<ReportStore> store;

    public ReportArchiveResolver(ObjectProvider<ReportStore> store) {
        this.store = store;
    }

    @Override
    public Resource resolveResource(HttpServletRequest request,
                                    String requestPath,
                                    List<? extends Resource> locations,
                                    ResourceResolverChain chain) {
        final String path = requestPath.startsWith("/") ? requestPath.substring(1) : requestPath;
        final String decoded;
        try {
            decoded = UriUtils.decode(path, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
        final int slash = decoded.indexOf('/');
        final String segment = slash < 0 ? decoded : decoded.substring(0, slash);
        String rest = slash < 0 ? "" : decoded.substring(slash + 1);
        if (!UUID_SEGMENT.matcher(segment).matches()) {
            return null;
        }
        final UUID uuid = UUID.fromString(segment.toLowerCase(Locale.ROOT));
        if (rest.isEmpty()) {
            rest = "index.html";
        } else {
            try {
                ReportOutput.checkName(rest);
            } catch (ReportGenerationException e) {
                return null;
            }
        }
        return store.getObject().openEntry(uuid, rest).orElse(null);
    }

    @Override
    public String resolveUrlPath(String resourcePath, List<? extends Resource> locations, ResourceResolverChain chain) {
        return null;
    }
}

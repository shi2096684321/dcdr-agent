package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 空间产物导出(V4.0 批 5): 单文件下载 + 打包 zip。
 *
 * <h2>为什么不新建导出记录表</h2>
 * 导出是即时动作, 不需要审计到"谁在什么时候导了哪个文件"的程度。真要审计,
 * {@link WorkspaceAuditor} 记一条摘要即可 —— 为一次点击建一张表, 换来的是又一份需要清理、
 * 需要归档、需要和空间删除对齐的数据, 不值得。
 *
 * <h2>为什么下载不另写一套读取</h2>
 * 预览({@link WorkspaceBrowserService#read})与下载走<b>同一条路径解析</b>(READ 意图)和
 * <b>同一个磁盘文件</b>: 因此"下载到的字节"与"预览看到的字节"必然一致 —— 它们没有第二份来源。
 * 两者的差别只在<b>准入条件</b>: 预览拒绝二进制、只放到 {@code max-file-size}(2MB);
 * 下载放行二进制、上限是 {@code max-download-file-size}(50MB)。用户要的就是原文件,
 * 拿"能预览"当"能下载"的门槛会让二进制产物永远拿不出去。
 *
 * <h2>为什么打包落到临时文件而不是边生成边流</h2>
 * zip 是顺序写的, 条目体积在写下去之前未知, 于是"边生成边流"必然拿不到 Content-Length,
 * 更麻烦的是错误只能发生在响应已提交之后 —— 第 137 个文件超限、或已被删, 此时既不能 400
 * 也不能改正文, 只能断连, 用户看到的是"下载了一个坏 zip"。先落临时文件则所有校验
 * (路径、存在性、条目数、总体积)都能在写响应头之前完成, 失败就是一个干净的 400。
 * 代价是一份临时磁盘占用, 因此 {@link #stream(Path)} 的调用方必须在流结束时删除它。
 *
 * <h2>为什么流是 Flux&lt;DataBuffer&gt; 而不是 Resource</h2>
 * 项目硬约束: 阻塞 IO 不能落在 Netty worker 上。这里把"打开文件 + 逐块读"整体订阅到
 * {@code boundedElastic}, Netty 只负责把已经读出来的 DataBuffer 写出去; 换成
 * {@code FileSystemResource} 就得依赖框架内部的读出方式, 那不是我们能保证的。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceExportService {

    /** 单块 64KB: 太大浪费堆, 太小把 syscall 次数放大 */
    private static final int CHUNK = 64 * 1024;

    /** Windows 文件名非法字符(另有控制字符单独处理) */
    private static final String ILLEGAL_NAME_CHARS = "\\/:*?\"<>|";

    private final WorkspacePathResolver resolver;
    private final WorkspaceProperties properties;
    private final WorkspaceArtifactService artifactService;

    /** 下载目标: 真实路径 + 原始文件名 + 字节数 */
    public record Download(Path file, String name, long size) {
    }

    /**
     * 一次打包的结果。
     *
     * @param file   临时 zip; 调用方在流结束时负责删除
     * @param name   建议的下载文件名(归档名, 不是条目名)
     * @param entries 实际写入的条目数(已去重)
     */
    public record Archive(Path file, String name, int entries, long bytes) {
    }

    // ===== 单文件 =====

    /**
     * 解析要下载的单个文件。
     * <p>
     * 与预览同一套 READ 意图: {@code ../}、绝对路径、盘符、UNC、符号链接逃逸、deny 敏感路径
     * 全部在这一步被拒 —— 下载通道不能成为绕过路径校验的第二个入口。
     */
    public Download forDownload(WorkspaceEntity workspace, String relPath) {
        if (relPath == null || relPath.isBlank()) {
            throw new BusinessException(400, "请提供要下载的文件路径");
        }
        Path file = resolver.resolve(workspace, relPath, WorkspaceIntent.READ);
        if (!Files.exists(file)) {
            throw new BusinessException(404, "文件不存在: " + relPath);
        }
        if (!Files.isRegularFile(file)) {
            // 目录不打包成 zip: 那是一次不可预期的递归遍历, 与"下载这个文件"不是一件事
            throw new BusinessException(400, "不是普通文件, 无法下载: " + relPath);
        }
        long size;
        try {
            size = Files.size(file);
        } catch (IOException e) {
            throw new BusinessException(500, "读取文件大小失败: " + e.getMessage());
        }
        long max = properties.getMaxDownloadFileSize();
        if (size > max) {
            throw new BusinessException(400, "文件过大(" + human(size) + "), 单文件下载上限 "
                    + human(max) + "; 请直接从磁盘取该文件");
        }
        return new Download(file, file.getFileName().toString(), size);
    }

    // ===== 打包 =====

    /**
     * 打包成 zip。
     *
     * @param paths 要导出的相对路径; 空列表表示"按 days 导出全部产物"
     * @param days  回看天数(仅在 paths 为空时生效), 口径复用产物聚合
     */
    public Archive pack(WorkspaceEntity workspace, List<String> paths, Integer days) {
        Path root = Paths.get(workspace.getRootPath()).toAbsolutePath().normalize();

        List<String> requested = new ArrayList<>();
        if (paths != null) {
            for (String p : paths) {
                if (p != null && !p.isBlank()) requested.add(p.trim());
            }
        }
        if (requested.isEmpty()) {
            // 复用产物聚合的判据(added && 未撤回): 在这里重算一遍就会出现
            // "界面上的产物"与"导出的产物"两份结论
            for (WorkspaceArtifactService.Artifact a : artifactService.list(workspace, days)) {
                requested.add(a.path());
            }
        }
        if (requested.isEmpty()) {
            throw new BusinessException(400, "没有可导出的产物");
        }

        int maxEntries = Math.max(1, properties.getMaxExportEntries());
        long maxBytes = properties.getMaxExportBytes();

        // 按"相对空间根的路径"去重: 同一文件可能被 a.txt / ./a.txt 两种写法带进来。
        // 不去重会在 zip 里出现两条同名条目, 解压后只剩一个 —— 用户以为导全了, 实际没有。
        Map<String, Path> entries = new LinkedHashMap<>();
        long declared = 0;
        for (String rel : requested) {
            Path file = resolver.resolve(workspace, rel, WorkspaceIntent.READ);
            if (!Files.isRegularFile(file)) {
                // 不静默跳过: "导出的包里少了几个文件"正是打包改成 POST 要解决的那类问题
                throw new BusinessException(400, "不是普通文件, 无法导出: " + rel);
            }
            String entryName = zipEntryName(resolver.relative(file, root));
            Path existing = entries.putIfAbsent(entryName, file);
            if (existing != null) continue;

            if (entries.size() > maxEntries) {
                throw new BusinessException(400, "单次打包最多 " + maxEntries + " 个文件, 请分批导出");
            }
            try {
                declared += Files.size(file);
            } catch (IOException e) {
                throw new BusinessException(500, "读取文件大小失败: " + e.getMessage());
            }
            if (declared > maxBytes) {
                throw new BusinessException(400, "打包内容超过上限(" + human(maxBytes)
                        + "), 请减少文件数量或分批导出");
            }
        }

        Path tmp = null;
        try {
            tmp = Files.createTempFile("dcdr-export-", ".zip");
            writeZip(tmp, entries);
            return new Archive(tmp, archiveName(workspace), entries.size(), Files.size(tmp));
        } catch (BusinessException e) {
            deleteQuietly(tmp);
            throw e;
        } catch (IOException e) {
            deleteQuietly(tmp);
            throw new BusinessException(500, "打包失败: " + e.getMessage());
        } catch (RuntimeException e) {
            deleteQuietly(tmp);
            throw e;
        }
    }

    /**
     * 写入 zip, 返回写入的原始字节数。
     * <p>
     * 边写边累计: 事前统计的体积只是估计 —— 打包期间文件可能被别的进程改写变大。
     * 真正的闸门是这里, 前一道只是让"明显超标"的情况不必先写一半才发现。
     */
    private long writeZip(Path tmp, Map<String, Path> entries) throws IOException {
        long max = properties.getMaxExportBytes();
        long total = 0;
        byte[] buf = new byte[CHUNK];
        try (OutputStream out = Files.newOutputStream(tmp);
             ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(out, CHUNK),
                     StandardCharsets.UTF_8)) {
            for (Map.Entry<String, Path> e : entries.entrySet()) {
                ZipEntry entry = new ZipEntry(e.getKey());
                try {
                    // 保留修改时间: 解压后一眼能看出这批产物是什么时候的
                    entry.setTime(Files.getLastModifiedTime(e.getValue()).toMillis());
                } catch (IOException ignored) {
                    // 时间拿不到不影响内容, 用当前时间即可
                }
                zip.putNextEntry(entry);
                try (InputStream in = Files.newInputStream(e.getValue())) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > max) {
                            throw new BusinessException(400, "打包内容超过上限(" + human(max)
                                    + "), 请减少文件数量或分批导出");
                        }
                        zip.write(buf, 0, n);
                    }
                }
                zip.closeEntry();
            }
        }
        return total;
    }

    /**
     * zip 内条目名必须是"相对空间根的路径": 不允许绝对路径, 不允许 {@code .}/{@code ..} 段。
     * <p>
     * 正常流程下 {@code resolver.resolve} 已经把越界拦掉了, 这里再判一次是防"以后有人
     * 换了条目名的来源"—— 一个含 {@code ..} 的条目名在解压时会写到用户选择的目录之外
     * (zip slip), 这类问题的代价远高于多一次字符串检查。
     */
    static String zipEntryName(String rel) {
        String name = rel == null ? "" : rel.replace('\\', '/');
        while (name.startsWith("/")) name = name.substring(1);
        if (name.isEmpty() || name.indexOf('\0') >= 0) {
            throw new BusinessException(400, "非法的导出路径");
        }
        for (String segment : name.split("/")) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new BusinessException(400, "导出路径不允许包含 . 或 ..: " + rel);
            }
        }
        // zip 条目名不经过文件系统, 但解压时会; 盘符形态(如 C:/x)同样要拦
        if (name.length() >= 2 && Character.isLetter(name.charAt(0)) && name.charAt(1) == ':') {
            throw new BusinessException(400, "导出路径不允许是绝对路径: " + rel);
        }
        return name;
    }

    // ===== 流 =====

    /**
     * 把文件转成数据流, <b>读取发生在 {@code boundedElastic}</b>:
     * Netty worker 只做"把已读出的块写出去", 不碰 {@code InputStream}。
     * <p>
     * 用 {@code Flux.using} 而不是自己管理 close: 取消(用户中途取消下载)与异常都要能关掉句柄,
     * 不然一次失败的下载会留下一个打开的文件直到 GC。
     */
    public static Flux<DataBuffer> stream(Path file) {
        return Flux.using(
                        () -> Files.newInputStream(file),
                        in -> Flux.<DataBuffer>generate(sink -> {
                            // 每块新分配: 下游是异步写出的, 复用同一块数组会让还在队列里的块被覆盖
                            byte[] buf = new byte[CHUNK];
                            try {
                                int n = in.read(buf);
                                if (n < 0) {
                                    sink.complete();
                                } else if (n == buf.length) {
                                    sink.next(DefaultDataBufferFactory.sharedInstance.wrap(buf));
                                } else {
                                    // 尾块不足一整块: 复制而不是把整个 buf 发下去, 否则正文尾部会多出上一块的残留
                                    sink.next(DefaultDataBufferFactory.sharedInstance
                                            .wrap(java.util.Arrays.copyOf(buf, n)));
                                }
                            } catch (IOException e) {
                                sink.error(e);
                            }
                        }),
                        in -> {
                            try {
                                in.close();
                            } catch (IOException e) {
                                log.debug("关闭下载流失败(可忽略): {}", e.getMessage());
                            }
                        })
                .subscribeOn(Schedulers.boundedElastic());
    }

    /** 临时文件删除: 失败只记日志, 不能因为清理失败把已经流完的响应变成错误 */
    public static void deleteQuietly(Path file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("删除导出临时文件失败(可手动清理): {} ({})", file, e.getMessage());
        }
    }

    // ===== 文件名 / 头 =====

    /**
     * RFC 5987 的 {@code Content-Disposition}。
     * <p>
     * 只给 {@code filename=} 时, 中文名与 {@code "} 会让头非法 —— 轻则文件名乱码, 重则浏览器
     * 直接丢弃整个头, 变成"用 URL 最后一段当文件名"。所以给两份: {@code filename=} 用
     * 纯 ASCII 兜底(老客户端), {@code filename*=UTF-8''} 带百分号编码(现代客户端优先取它)。
     */
    public static String contentDisposition(String filename) {
        String name = sanitizeName(filename);
        return "attachment; filename=\"" + asciiFallback(name) + "\"; filename*=UTF-8''" + encodeRfc5987(name);
    }

    /** 去掉 Windows 非法字符与控制字符: 这些字符在保存时会被系统拒绝或截断 */
    static String sanitizeName(String filename) {
        String name = (filename == null || filename.isBlank()) ? "download" : filename.trim();
        StringBuilder sb = new StringBuilder(name.length());
        for (char c : name.toCharArray()) {
            if (c < 0x20 || c == 0x7F || ILLEGAL_NAME_CHARS.indexOf(c) >= 0) {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? "download" : out;
    }

    /** 非 ASCII 一律替换: 这一份只是老客户端的兜底, 真正的名字在 filename* 里 */
    private static String asciiFallback(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        for (char c : name.toCharArray()) {
            sb.append(c < 0x20 || c > 0x7E || c == '"' ? '_' : c);
        }
        return sb.toString();
    }

    /** attr-char 之外一律按 UTF-8 字节百分号编码(大写十六进制) */
    static String encodeRfc5987(String name) {
        StringBuilder sb = new StringBuilder();
        for (byte b : name.getBytes(StandardCharsets.UTF_8)) {
            int v = b & 0xFF;
            char c = (char) v;
            boolean attr = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || "!#$&+-.^_`|~".indexOf(c) >= 0;
            if (attr) {
                sb.append(c);
            } else {
                sb.append('%').append(String.format(Locale.ROOT, "%02X", v));
            }
        }
        return sb.toString();
    }

    private static String archiveName(WorkspaceEntity workspace) {
        String base = sanitizeName(workspace == null ? null : workspace.getName());
        // 空格在下载名里合法, 但替换成 '-' 更省事: 免去各浏览器对引号内空格的处理差异
        base = base.replace(' ', '-');
        return base + "-artifacts-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + ".zip";
    }

    private static String human(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f GB", bytes / 1024.0 / 1024 / 1024);
        if (bytes >= 1024L * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024);
        if (bytes >= 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return bytes + " B";
    }
}

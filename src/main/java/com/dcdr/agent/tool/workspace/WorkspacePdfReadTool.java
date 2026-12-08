package com.dcdr.agent.tool.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.rag.reader.DocumentReader;
import com.dcdr.agent.rag.reader.DocumentReaderRegistry;
import com.dcdr.agent.rag.reader.PdfReader;
import com.dcdr.agent.workspace.WorkspaceContextResolver;
import com.dcdr.agent.workspace.WorkspaceIntent;
import com.dcdr.agent.workspace.WorkspacePathResolver;
import com.dcdr.agent.workspace.WorkspaceProperties;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

/**
 * 读取工作区内的 PDF，返回抽取的纯文本。
 * <p>
 * 为什么单独一个工具而不是改 {@code workspace_read}：后者按行分页、带行号，
 * PDF 抽取结果是按页的连续文本，混进同一个 schema 会让模型传 offset/limit 进去却拿不到对应语义。
 * <p>
 * 路径校验复用 {@link WorkspacePathResolver} 的 READ 意图（与 workspace_read 同一套 deny / 软链接 /
 * 档位规则），解析复用 RAG 已有的 {@link DocumentReaderRegistry}——OCR 能不能用由
 * {@code agent.rag.ocr.enabled} 决定，本工具只额外加一道默认关闭的成本闸门。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "agent.workspace.enabled", havingValue = "true")
public class WorkspacePdfReadTool extends AbstractWorkspaceTool {

    public static final String NAME = "workspace_pdf_read";

    private static final String EXTENSION = "pdf";

    private final WorkspaceContextResolver contextResolver;
    private final WorkspacePathResolver pathResolver;
    private final WorkspaceProperties properties;
    private final DocumentReaderRegistry readerRegistry;

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        WorkspaceProperties.PdfReadConfig cfg = properties.getPdfRead();
        return "读取工作区内的 PDF 文件，返回抽取的纯文本（一次性返回，不支持分页）。"
                + "只接受 path 参数；要看多个 PDF 请分多次调用。"
                + "文字版 PDF 直接抽取；扫描版默认读不到文本，需部署方打开 "
                + "agent.workspace.pdf-read.ocr-enabled 且 agent.rag.ocr.enabled=true 才会逐页 OCR（有费用）。"
                + "单文件上限 " + (cfg.getMaxFileSize() / 1024 / 1024) + "MB，单次最多回灌 "
                + properties.getMaxReadChars() + " 字符，超出后截断且不提供分页。" + PATH_NOTE;
    }

    @Override
    public JsonObjectSchema getParameters() {
        return JsonObjectSchema.builder()
                .addProperty("path", JsonStringSchema.builder()
                        .description("要读取的 PDF 相对路径").build())
                .build();
    }

    @Override
    public boolean untrustedOutput() {
        // PDF 正文来自外部文档，可能与 README 一样藏着写给模型的指令
        return true;
    }

    @Override
    public String execute(Map<String, Object> params) {
        return run(() -> {
            String path = getString(params, "path");
            if (path == null || path.isBlank()) {
                throw new BusinessException(400, "请提供 path（PDF 相对路径）");
            }
            WorkspaceEntity ws = contextResolver.current();
            Path file = pathResolver.resolve(ws, path, WorkspaceIntent.READ);
            if (!Files.exists(file) || !Files.isRegularFile(file)) {
                throw new BusinessException(404, "PDF 文件不存在或不是普通文件: " + path);
            }
            String fileName = file.getFileName().toString();
            if (!fileName.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                throw new BusinessException(400, "只支持 .pdf 文件: " + path);
            }

            long size = sizeOf(file);
            long limit = properties.getPdfRead().getMaxFileSize();
            if (size > limit) {
                throw new BusinessException(400, "PDF 过大(" + humanSize(size) + "), 上限 " + humanSize(limit));
            }

            String text = extract(file);
            if (text == null || text.isBlank()) {
                throw new BusinessException(400, "PDF 没有可提取的文本（可能是扫描版）。"
                        + "可打开 agent.workspace.pdf-read.ocr-enabled（同时需 agent.rag.ocr.enabled=true）走 OCR，"
                        + "或把文档上传到知识库解析。");
            }
            return format(path, text);
        });
    }

    /** OCR 闸门默认关：开了也只复用 RAG 已经选好的 reader，不在这里重复装配 QwenOcrClient */
    private DocumentReader resolveReader() {
        if (properties.getPdfRead().isOcrEnabled()
                && readerRegistry.supportedExtensions().contains(EXTENSION)) {
            return readerRegistry.get(EXTENSION);
        }
        return new PdfReader();
    }

    private String extract(Path file) {
        DocumentReader reader = resolveReader();
        try (InputStream in = Files.newInputStream(file)) {
            return reader.read(in);
        } catch (IOException e) {
            throw new BusinessException(500, "打开 PDF 失败: " + e.getMessage());
        } catch (RuntimeException e) {
            log.warn("PDF 解析失败: {}", file, e);
            throw new BusinessException(500, "解析 PDF 失败: " + e.getMessage());
        }
    }

    private String format(String path, String text) {
        int budget = properties.getMaxReadChars();
        StringBuilder out = new StringBuilder("[workspace_pdf_read] ").append(path)
                .append(" (共 ").append(text.length()).append(" 字符");
        if (text.length() <= budget) {
            return out.append(")\n").append(text).toString();
        }
        return out.append(", 仅显示前 ").append(budget)
                .append(" 字符；本工具不支持分页，需要定位片段请用知识库检索)\n")
                .append(text, 0, budget).toString();
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            throw new BusinessException(500, "读取 PDF 大小失败: " + e.getMessage());
        }
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + "B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1fKB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1fMB", bytes / 1024.0 / 1024.0);
    }
}

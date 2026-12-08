package com.dcdr.agent.tool.workspace;

import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.rag.reader.DocumentReaderRegistry;
import com.dcdr.agent.rag.reader.PdfReader;
import com.dcdr.agent.workspace.WorkspaceAccess;
import com.dcdr.agent.workspace.WorkspaceContextResolver;
import com.dcdr.agent.workspace.WorkspacePathResolver;
import com.dcdr.agent.workspace.WorkspaceProperties;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** {@code workspace_pdf_read}: 路径校验、PDF 文本抽取与体积闸门。 */
class WorkspacePdfReadToolTest {

    @TempDir
    Path root;

    private WorkspaceProperties properties;
    private WorkspaceContextResolver contextResolver;
    private WorkspacePdfReadTool tool;

    @BeforeEach
    void setUp() throws IOException {
        properties = new WorkspaceProperties();
        contextResolver = mock(WorkspaceContextResolver.class);
        DocumentReaderRegistry registry = new DocumentReaderRegistry();
        registry.register(new PdfReader());
        tool = new WorkspacePdfReadTool(contextResolver,
                new WorkspacePathResolver(properties), properties, registry);

        WorkspaceEntity ws = new WorkspaceEntity();
        ws.setId("ws_1");
        ws.setName("temp");
        ws.setRootPath(root.toRealPath().toString());
        ws.setAccessLevel(WorkspaceAccess.READ);
        when(contextResolver.current()).thenReturn(ws);
    }

    @Test
    @DisplayName("文字版 PDF: 抽出正文并带工具名标签")
    void readsTextPdf() throws IOException {
        writePdf(root.resolve("report.pdf"), "hello pdf");

        String result = tool.execute(Map.of("path", "report.pdf"));

        assertTrue(result.startsWith("[workspace_pdf_read] report.pdf"), result);
        assertTrue(result.contains("hello pdf"), result);
    }

    @Test
    @DisplayName("非 PDF 文件: 明确拒绝, 不尝试当二进制文本读")
    void rejectsNonPdf() throws IOException {
        Files.writeString(root.resolve("note.txt"), "not a pdf");

        String result = tool.execute(Map.of("path", "note.txt"));

        assertTrue(result.contains("只支持 .pdf"), result);
    }

    @Test
    @DisplayName("越界路径: 复用 workspace_read 的同一套路径校验")
    void rejectsEscapingPath() {
        String result = tool.execute(Map.of("path", "../outside.pdf"));

        assertTrue(result.startsWith("操作失败"), result);
        assertFalse(result.contains("secret"), result);
    }

    @Test
    @DisplayName("输出超预算: 截断并告知不支持分页, 不静默丢内容")
    void truncatesToBudget() throws IOException {
        writePdf(root.resolve("long.pdf"), "abcdefghij");
        properties.setMaxReadChars(5);

        String result = tool.execute(Map.of("path", "long.pdf"));

        assertTrue(result.contains("仅显示前 5 字符"), result);
        assertTrue(result.endsWith("abcde"), result);
    }

    @Test
    @DisplayName("扫描版 OCR 默认关闭, 结果按不可信数据对待")
    void ocrDisabledByDefault() {
        assertFalse(properties.getPdfRead().isOcrEnabled());
        assertTrue(tool.untrustedOutput());
    }

    private static void writePdf(Path target, String text) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(72, 700);
                content.showText(text);
                content.endText();
            }
            doc.save(target.toFile());
        }
    }
}

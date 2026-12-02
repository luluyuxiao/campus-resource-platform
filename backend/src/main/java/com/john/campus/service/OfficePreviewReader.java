package com.john.campus.service;

import com.john.campus.service.StructuredFilePreviewService.Preview;
import com.john.campus.service.StructuredFilePreviewService.Section;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/** 从允许的 OOXML 部件读取文本，渲染端不接收文档自带的 HTML 或链接。 */
final class OfficePreviewReader {

    private static final Set<String> WORD = namespaces("wordprocessingml");
    private static final Set<String> PRESENTATION = namespaces("presentationml");
    private static final Set<String> DRAWING = namespaces("drawingml");
    private static final Set<String> SHEET = namespaces("spreadsheetml");
    private static final String REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String STRICT_REL = "http://purl.oclc.org/ooxml/officeDocument/relationships";
    private static final String PACKAGE_REL = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final Pattern SLIDE_PART = Pattern.compile("ppt/slides/[A-Za-z0-9_.-]+\\.xml");
    private static final int MAX_PART_BYTES = 1024 * 1024;
    private static final int MAX_TOTAL_XML_BYTES = 6 * 1024 * 1024;
    private static final int MAX_SECTIONS = 30;

    private final ZipFile zip;
    private final XMLInputFactory xmlFactory = XMLInputFactory.newDefaultFactory();
    private int remainingBytes = MAX_TOTAL_XML_BYTES;

    private OfficePreviewReader(ZipFile zip) {
        this.zip = zip;
        xmlFactory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        xmlFactory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        xmlFactory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
    }

    static Preview read(String format, ZipFile zip) throws IOException, XMLStreamException {
        OfficePreviewReader reader = new OfficePreviewReader(zip);
        return switch (format) {
            case "docx" -> reader.word();
            case "pptx" -> reader.presentation();
            case "xlsx" -> reader.workbook();
            default -> throw new IOException("Unexpected Office format");
        };
    }

    private Preview word() throws IOException, XMLStreamException {
        Text text = readPart("word/document.xml", WORD, "document", xml -> text(xml, WORD, 30_000));
        return new Preview("docx", List.of(new Section("正文", text.value())), List.of(), text.truncated(), null);
    }

    private Preview presentation() throws IOException, XMLStreamException {
        List<String> orderedIds = readPart("ppt/presentation.xml", PRESENTATION, "presentation", OfficePreviewReader::slideIds);
        List<Section> slides = new ArrayList<>();
        boolean truncated = orderedIds.size() > MAX_SECTIONS;
        if (!orderedIds.isEmpty()) {
            Map<String, String> targets = readPart("ppt/_rels/presentation.xml.rels", Set.of(PACKAGE_REL),
                    "Relationships", OfficePreviewReader::slideTargets);
            for (int index = 0; index < Math.min(MAX_SECTIONS, orderedIds.size()); index++) {
                String target = targets.get(orderedIds.get(index));
                if (target == null) throw new IOException("Missing slide relationship");
                Text text = readPart(target, PRESENTATION, "sld", xml -> text(xml, DRAWING, 2400));
                slides.add(new Section("幻灯片 " + (index + 1), text.value()));
                truncated |= text.truncated();
            }
        }
        return new Preview("pptx", slides, List.of(), truncated, null);
    }

    private Preview workbook() throws IOException, XMLStreamException {
        List<Section> sheets = readPart("xl/workbook.xml", SHEET, "workbook", xml -> {
            List<Section> names = new ArrayList<>();
            while (xml.hasNext()) {
                if (next(xml) == XMLStreamConstants.START_ELEMENT && is(xml, SHEET, "sheet")) {
                    String name = xml.getAttributeValue(null, "name");
                    if (name == null || name.isBlank() || name.length() > 128) throw new XMLStreamException("Invalid sheet name");
                    names.add(new Section(name, ""));
                    if (names.size() > MAX_SECTIONS) break;
                }
            }
            return names;
        });
        return new Preview("xlsx", sheets.subList(0, Math.min(MAX_SECTIONS, sheets.size())), List.of(),
                sheets.size() > MAX_SECTIONS, null);
    }

    private static List<String> slideIds(XMLStreamReader xml) throws XMLStreamException {
        List<String> ids = new ArrayList<>();
        while (xml.hasNext()) {
            if (next(xml) == XMLStreamConstants.START_ELEMENT && is(xml, PRESENTATION, "sldId")) {
                String id = xml.getAttributeValue(REL, "id");
                if (id == null) id = xml.getAttributeValue(STRICT_REL, "id");
                if (id == null || id.isBlank()) throw new XMLStreamException("Missing slide id");
                ids.add(id);
                if (ids.size() > MAX_SECTIONS) break;
            }
        }
        return ids;
    }

    private static Map<String, String> slideTargets(XMLStreamReader xml) throws XMLStreamException {
        Map<String, String> targets = new HashMap<>();
        while (xml.hasNext()) {
            if (next(xml) != XMLStreamConstants.START_ELEMENT || !"Relationship".equals(xml.getLocalName())
                    || !PACKAGE_REL.equals(xml.getNamespaceURI())) continue;
            String type = xml.getAttributeValue(null, "Type");
            if (!(REL + "/slide").equals(type) && !(STRICT_REL + "/slide").equals(type)) continue;
            String id = xml.getAttributeValue(null, "Id");
            String target = xml.getAttributeValue(null, "Target");
            if (id == null || target == null || "External".equalsIgnoreCase(xml.getAttributeValue(null, "TargetMode"))) {
                throw new XMLStreamException("Invalid slide relationship");
            }
            String part = target.startsWith("/") ? target.substring(1) : "ppt/" + target;
            if (!SLIDE_PART.matcher(part).matches() || targets.putIfAbsent(id, part) != null) {
                throw new XMLStreamException("Invalid slide part");
            }
        }
        return targets;
    }

    private static Text text(XMLStreamReader xml, Set<String> namespace, int limit) throws XMLStreamException {
        StringBuilder output = new StringBuilder();
        while (xml.hasNext()) {
            int event = next(xml);
            if (event == XMLStreamConstants.START_ELEMENT) {
                if (is(xml, namespace, "t")) output.append(xml.getElementText());
                else if (is(xml, namespace, "tab")) output.append('\t');
                else if (is(xml, namespace, "br")) output.append('\n');
            } else if (event == XMLStreamConstants.END_ELEMENT && is(xml, namespace, "p")) {
                output.append('\n');
            }
            if (output.length() > limit) {
                int end = Character.isHighSurrogate(output.charAt(limit - 1)) ? limit - 1 : limit;
                return new Text(output.substring(0, end).strip(), true);
            }
        }
        return new Text(output.toString().strip(), false);
    }

    private <T> T readPart(String part, Set<String> namespace, String root, XmlReader<T> reader)
            throws IOException, XMLStreamException {
        var entry = zip.getEntry(part);
        int limit = Math.min(MAX_PART_BYTES, remainingBytes);
        if (entry == null || entry.getSize() > limit) throw new IOException("Office XML missing or too large");
        try (var input = zip.getInputStream(entry)) {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("Office XML exceeds preview budget");
            remainingBytes -= bytes.length;
            XMLStreamReader xml = xmlFactory.createXMLStreamReader(new ByteArrayInputStream(bytes));
            try {
                while (xml.hasNext()) {
                    if (next(xml) != XMLStreamConstants.START_ELEMENT) continue;
                    if (!is(xml, namespace, root)) throw new XMLStreamException("Unexpected Office root");
                    return reader.read(xml);
                }
                throw new XMLStreamException("Missing Office root");
            } finally {
                xml.close();
            }
        }
    }

    private static int next(XMLStreamReader xml) throws XMLStreamException {
        int event = xml.next();
        if (event == XMLStreamConstants.DTD) throw new XMLStreamException("DTD is not allowed for previews");
        return event;
    }

    private static boolean is(XMLStreamReader xml, Set<String> namespaces, String localName) {
        String uri = xml.getNamespaceURI();
        return localName.equals(xml.getLocalName()) && uri != null && namespaces.contains(uri);
    }

    private static Set<String> namespaces(String name) {
        return Set.of("http://schemas.openxmlformats.org/" + name + "/2006/main", "http://purl.oclc.org/ooxml/" + name + "/main");
    }

    private record Text(String value, boolean truncated) {
    }

    @FunctionalInterface
    private interface XmlReader<T> {
        T read(XMLStreamReader xml) throws XMLStreamException;
    }
}

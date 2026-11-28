package app.certeditor.recipient;

import app.certeditor.common.ApiException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Reads an uploaded CSV or XLSX (first sheet) into a header row plus rows of text values. */
@Component
public class TabularParser {
    public static final int MAX_ROWS = 5000;

    public record Table(List<String> headers, List<Map<String, String>> rows) { }

    public Table parse(String filename, byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw ApiException.badRequest("The file is empty.");
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        boolean zip = bytes.length > 4 && bytes[0] == 'P' && bytes[1] == 'K';
        if (name.endsWith(".xlsx") || zip) return xlsx(bytes);
        if (name.endsWith(".xls")) throw ApiException.invalid("Old .xls files are not supported. Save it as .xlsx or .csv.", null);
        return csv(new String(bytes, StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ CSV (RFC 4180, with ; or tab detected)

    Table csv(String text) {
        if (!text.isEmpty() && text.charAt(0) == '﻿') text = text.substring(1);
        char delim = detect(text);
        List<List<String>> records = new ArrayList<>();
        List<String> cur = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') { field.append('"'); i++; } else quoted = false;
                } else field.append(c);
            } else if (c == '"' && field.length() == 0) {
                quoted = true;
            } else if (c == delim) {
                cur.add(field.toString()); field.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                cur.add(field.toString()); field.setLength(0);
                records.add(cur); cur = new ArrayList<>();
                if (records.size() > MAX_ROWS + 1) throw tooMany();
            } else field.append(c);
        }
        if (quoted) throw ApiException.invalid("The CSV has a quote (\") that is never closed.", null);
        if (field.length() > 0 || !cur.isEmpty()) { cur.add(field.toString()); records.add(cur); }
        return table(records);
    }

    private static char detect(String text) {
        int nl = text.indexOf('\n');
        String first = nl < 0 ? text : text.substring(0, nl);
        int commas = count(first, ','), semis = count(first, ';'), tabs = count(first, '\t');
        return tabs > commas && tabs >= semis ? '\t' : semis > commas ? ';' : ',';
    }

    private static int count(String s, char c) { return (int) s.chars().filter(x -> x == c).count(); }

    // ------------------------------------------------------------------ XLSX

    Table xlsx(byte[] bytes) {
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sheet = wb.getSheetAt(0);
            DataFormatter fmt = new DataFormatter(Locale.ENGLISH);
            FormulaEvaluator eval = wb.getCreationHelper().createFormulaEvaluator();
            List<List<String>> records = new ArrayList<>();
            int width = 0;
            for (Row row : sheet) {
                if (records.size() > MAX_ROWS + 1) throw tooMany();
                List<String> rec = new ArrayList<>();
                int last = Math.max(row.getLastCellNum(), 0);
                if (records.isEmpty()) width = last;
                for (int c = 0; c < Math.max(width, last); c++) {
                    Cell cell = row.getCell(c);
                    rec.add(cell == null ? "" : cellText(cell, fmt, eval));
                }
                // keep row positions so error messages match the spreadsheet's row numbers
                while (records.size() < row.getRowNum()) records.add(new ArrayList<>());
                records.add(rec);
            }
            return table(records);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw ApiException.invalid("The spreadsheet could not be read. Save it again as .xlsx or .csv and retry.", null);
        }
    }

    private static String cellText(Cell cell, DataFormatter fmt, FormulaEvaluator eval) {
        CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
        if (type == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
            return cell.getLocalDateTimeCellValue().toLocalDate().toString();
        }
        return fmt.formatCellValue(cell, eval).trim();
    }

    // ------------------------------------------------------------------ common

    private static Table table(List<List<String>> records) {
        while (!records.isEmpty() && blank(records.get(0))) records.remove(0);
        if (records.isEmpty()) throw ApiException.invalid("The file has no header row.", null);
        List<String> headers = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<String> head = records.get(0);
        for (int i = 0; i < head.size(); i++) {
            String h = head.get(i).trim();
            if (h.isEmpty()) h = "column_" + (i + 1);
            String base = h;
            for (int n = 2; !seen.add(h.toLowerCase(Locale.ROOT)); n++) h = base + "_" + n;
            headers.add(h);
        }
        List<Map<String, String>> rows = new ArrayList<>();
        for (int r = 1; r < records.size(); r++) {
            List<String> rec = records.get(r);
            if (blank(rec)) continue;
            Map<String, String> m = new LinkedHashMap<>();
            m.put("_row", String.valueOf(r + 1));
            for (int i = 0; i < headers.size(); i++) m.put(headers.get(i), i < rec.size() ? rec.get(i).trim() : "");
            rows.add(m);
        }
        if (rows.size() > MAX_ROWS) throw tooMany();
        return new Table(headers, rows);
    }

    private static boolean blank(List<String> rec) { return rec.stream().allMatch(s -> s == null || s.isBlank()); }

    private static ApiException tooMany() {
        return ApiException.invalid("The file has more than " + MAX_ROWS + " rows. Split it into smaller files.", null);
    }
}

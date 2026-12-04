package io.github.nabehhq.nabeh.api;

/**
 * Supported report export formats.
 * <p>
 * v1 supports CSV and XLSX only. PDF and "Data sheet" are explicitly excluded (§20 Future Work). The {@code id} is the
 * stable wire value ("csv", "xlsx"), never the enum constant name ("XLSX").
 */
public enum ReportFormat {
    CSV("csv", "text/csv; charset=utf-8", "csv"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx");

    private final String id;
    private final String contentType;
    private final String extension;

    ReportFormat(String id, String contentType, String extension) {
        this.id = id;
        this.contentType = contentType;
        this.extension = extension;
    }

    public String id() {
        return id;
    }

    public String contentType() {
        return contentType;
    }

    public String extension() {
        return extension;
    }

    public static ReportFormat fromId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("report format id must not be blank");
        }
        for (ReportFormat format : values()) {
            if (format.id.equalsIgnoreCase(id.trim())) {
                return format;
            }
        }
        throw new IllegalArgumentException("Unsupported report format: '" + id + "'. Supported formats: csv, xlsx");
    }

    @Override
    public String toString() {
        return id;
    }
}

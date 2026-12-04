package io.github.nabehhq.nabeh.core.continuation;

import org.jspecify.annotations.Nullable;

/**
 * Deterministic, zero-LLM bilingual natural-language summaries for continuation pages and boundary conditions.
 */
public final class ContinuationAnswerFormatter {

    private ContinuationAnswerFormatter() {
    }

    public static String formatPageSummary(String language, int offset, int returnedCount, @Nullable Long totalRowCount,
            boolean hasMore, boolean capReached, boolean reportRecommended, int maxOffset) {
        boolean ar = isArabic(language);
        long start = (long) offset + 1L;
        long end = (long) offset + returnedCount;

        if (returnedCount == 0) {
            return formatAlreadyExhausted(language, totalRowCount, false);
        }

        if (capReached) {
            String totalPartAr = totalRowCount != null ? " من أصل " + totalRowCount : "";
            String totalPartEn = totalRowCount != null ? " of " + totalRowCount : "";
            if (ar) {
                return reportRecommended
                        ? "عرض الصفوف " + start + "–" + end + totalPartAr + ". الحد الأقصى للعرض التفاعلي هو "
                                + maxOffset + " صف — يمكنك تصدير تقرير كامل (CSV/XLSX) للحصول على جميع النتائج."
                        : "عرض الصفوف " + start + "–" + end + totalPartAr + ". الحد الأقصى للعرض التفاعلي هو "
                                + maxOffset + " صف — يمكنك تضييق شروط البحث أو تجميع النتائج لعرض بيانات أكثر.";
            }
            return reportRecommended
                    ? "Showing rows " + start + "–" + end + totalPartEn + ". Interactive chat is capped at " + maxOffset
                            + " rows — run a full report (CSV/XLSX) to export all rows."
                    : "Showing rows " + start + "–" + end + totalPartEn + ". Interactive chat is capped at " + maxOffset
                            + " rows — narrow your filters or aggregate the query to inspect more data.";
        }

        if (!hasMore) {
            if (offset == 0) {
                return ar ? "عرض جميع الصفوف (" + returnedCount + " صفاً)."
                        : "Showing all " + returnedCount + " matching rows.";
            }
            if (ar) {
                return totalRowCount != null
                        ? "عرض آخر " + returnedCount + " صفاً (الصفوف " + start + "–" + end + " من أصل " + totalRowCount
                                + ")."
                        : "عرض آخر " + returnedCount + " صفاً (الصفوف " + start + "–" + end + ").";
            }
            return totalRowCount != null
                    ? "Showing the final " + returnedCount + " rows (" + start + "–" + end + " of " + totalRowCount
                            + ")."
                    : "Showing the final " + returnedCount + " rows (" + start + "–" + end + ").";
        }

        if (ar) {
            return totalRowCount != null
                    ? "عرض الصفوف " + start + "–" + end + " من أصل " + totalRowCount
                            + ". اكتب «المزيد» أو «التالي» لعرض الدفعة التالية."
                    : "عرض الصفوف " + start + "–" + end + " (توجد نتائج إضافية). اكتب «المزيد» أو «التالي» للمتابعة.";
        }
        return totalRowCount != null
                ? "Showing rows " + start + "–" + end + " of " + totalRowCount
                        + ". Say \"more\" or \"next\" to view the next batch."
                : "Showing rows " + start + "–" + end + " (more rows available). Say \"more\" or \"next\" to continue.";
    }

    public static String formatAlreadyExhausted(String language, @Nullable Long totalRowCount,
            boolean scalarAggregate) {
        boolean ar = isArabic(language);
        if (scalarAggregate) {
            return ar ? "أرجع الاستعلام السابق قيمة ملخصة واحدة؛ لا توجد صفوف إضافية للعرض."
                    : "The previous query returned a single summary value; there are no additional rows to display.";
        }
        if (totalRowCount != null) {
            return ar ? "تم عرض جميع النتائج المطابقة (" + totalRowCount + " صفاً) بالفعل."
                    : "All " + totalRowCount + " matching rows have already been displayed.";
        }
        return ar ? "تم عرض جميع النتائج المطابقة بالفعل." : "All matching rows have already been displayed.";
    }

    public static String formatPageOutOfRange(String language, int targetPage, @Nullable Long totalRowCount,
            int pageSize) {
        boolean ar = isArabic(language);
        if (totalRowCount != null && totalRowCount > 0 && pageSize > 0) {
            long totalPages = (totalRowCount + pageSize - 1L) / pageSize;
            return ar
                    ? "لا توجد نتائج في الصفحة رقم " + targetPage + " (تتوفر " + totalPages + " صفحات لـ "
                            + totalRowCount + " صفاً)."
                    : "No results found on page " + targetPage + " (" + totalPages
                            + (totalPages == 1 ? " page" : " pages") + " available for " + totalRowCount + " rows).";
        }
        return ar ? "لا توجد نتائج في الصفحة رقم " + targetPage + "." : "No results found on page " + targetPage + ".";
    }

    public static String formatAlreadyFirstPage(String language, int firstPageSize) {
        boolean ar = isArabic(language);
        int end = Math.max(1, firstPageSize);
        return ar ? "أنت بالفعل في الصفحة الأولى (الصفوف 1–" + end + ")."
                : "You are already on the first page (rows 1–" + end + ").";
    }

    public static String formatNoActiveQuery(String language) {
        return isArabic(language) ? "لا توجد نتائج استعلام سابقة في هذه المحادثة للمتابعة. اطرح سؤالاً أولاً."
                : "There is no active query result in this conversation to continue. Ask a question first.";
    }

    public static String formatInvalidNumber(String language) {
        return isArabic(language) ? "يرجى إدخال رقم صفحة أو عدد صفوف صحيح أكبر من صفر."
                : "Please specify a valid page number or row count greater than zero.";
    }

    public static String formatInvalidCountTooLarge(String language, int maxLimit) {
        return isArabic(language) ? "عدد الصفوف المطلوب يتجاوز الحد المسموح (" + maxLimit + ")."
                : "Requested row count exceeds the permitted limit (" + maxLimit + ").";
    }

    private static boolean isArabic(@Nullable String language) {
        return "ar".equalsIgnoreCase(language);
    }
}

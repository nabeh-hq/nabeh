Report ready: ${scheduleName}

Your scheduled report is ready to download.
<#if savedQueryName?has_content>Saved query: ${savedQueryName}
</#if>Format: ${formatLabel}
Rows: ${rowCountFormatted}
Size: ${byteSizeFormatted}
Generated: ${generatedAtDisplay} (${timezone})
Expires: ${expiresAtDisplay} (${timezone})

Download Report: ${appBaseUrl}/?download=${reportId}
Open Nabeh: ${appBaseUrl}/

Sign-in is required to download this report. This file expires on ${expiresAtDisplay} (${timezone}).

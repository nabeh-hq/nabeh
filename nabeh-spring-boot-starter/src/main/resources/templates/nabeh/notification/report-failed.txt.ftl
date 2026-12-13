Scheduled report failed: ${scheduleName}

A scheduled report run failed to complete.
<#if savedQueryName?has_content>Saved query: ${savedQueryName}
</#if><#if formatLabel?has_content>Format: ${formatLabel}
</#if>Time: ${generatedAtDisplay} (${timezone})
<#if errorCode?has_content>Error code: ${errorCode}
</#if><#if safeErrorMessage?has_content>Details: ${safeErrorMessage}
</#if>
Open Nabeh and review the saved query or schedule run history before the next scheduled slot.
Open Nabeh: ${appBaseUrl}/

Sign-in is required to inspect schedules and run history in Nabeh.

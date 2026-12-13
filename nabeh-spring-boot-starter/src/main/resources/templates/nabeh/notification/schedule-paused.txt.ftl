Schedule paused: ${scheduleName}

This schedule was automatically paused and will not run again until you review and re-enable it.
<#if savedQueryName?has_content>Saved query: ${savedQueryName}
</#if><#if pausedReason?has_content>Pause reason: ${pausedReason}
</#if><#if errorCode?has_content>Error code: ${errorCode}
</#if><#if safeErrorMessage?has_content>Details: ${safeErrorMessage}
</#if>Paused at: ${generatedAtDisplay} (${timezone})

Open Nabeh to fix the underlying saved query or schedule configuration, then turn the schedule back on.
Open Nabeh: ${appBaseUrl}/

Sign-in is required to update or re-enable this schedule in Nabeh.

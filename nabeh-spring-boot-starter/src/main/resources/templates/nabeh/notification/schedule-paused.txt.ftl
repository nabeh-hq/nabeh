${msgPausedHeading}

${msgPausedLead}
<#if savedQueryName?has_content>${msgQueryLabel}: ${savedQueryName}
</#if><#if pausedReason?has_content>${msgPauseReasonLabel}: ${pausedReason}
</#if><#if errorCode?has_content>${msgErrorCodeLabel}: ${errorCode}
</#if><#if safeErrorMessage?has_content>${msgDetailsLabel}: ${safeErrorMessage}
</#if>${msgPausedAtLabel}: ${generatedAtDisplay} (${timezone})

${msgPausedBody}
${msgOpenNabeh}: ${appBaseUrl}/

${msgPausedFooter}

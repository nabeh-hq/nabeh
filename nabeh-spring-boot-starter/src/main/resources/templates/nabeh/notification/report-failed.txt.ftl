${msgFailedHeading}

${msgFailedLead}
<#if savedQueryName?has_content>${msgQueryLabel}: ${savedQueryName}
</#if><#if formatLabel?has_content>${msgFormatLabel}: ${formatLabel}
</#if>${msgTimeLabel}: ${generatedAtDisplay} (${timezone})
<#if errorCode?has_content>${msgErrorCodeLabel}: ${errorCode}
</#if><#if safeErrorMessage?has_content>${msgDetailsLabel}: ${safeErrorMessage}
</#if>
${msgFailedBody}
${msgOpenNabeh}: ${appBaseUrl}/

${msgFailedFooter}

${msgReadyHeading}

${msgReadyLead}
<#if savedQueryName?has_content>${msgQueryLabel}: ${savedQueryName}
</#if>${msgFormatLabel}: ${formatLabel}
${msgRowsLabel}: ${rowCountFormatted}
${msgSizeLabel}: ${byteSizeFormatted}
${msgGeneratedAtLabel}: ${generatedAtDisplay} (${timezone})
${msgExpiresAtLabel}: ${expiresAtDisplay} (${timezone})

${msgDownloadReport}: ${appBaseUrl}/?download=${reportId}
${msgOpenNabeh}: ${appBaseUrl}/

${msgReadyFooter}

<#import "_layout.ftlh" as layout>
<@layout.emailLayout
  statusLabel=msgStatusReady
  badgeColor="#166534"
  badgeBg="#dcfce7"
  appBaseUrl=appBaseUrl
  footerNote=msgReadyFooter>

  <h1 style="margin:0 0 8px 0;font-size:20px;line-height:1.3;color:#0f172a;" dir="auto">${scheduleName}</h1>
  <p style="margin:0 0 20px 0;font-size:14px;line-height:1.5;color:#475569;">${msgReadyLead}</p>

  <table role="presentation" cellpadding="0" cellspacing="0" width="100%" style="margin:0 0 24px 0;border-collapse:collapse;font-size:13px;">
    <#if savedQueryName?has_content>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">${msgQueryLabel}</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;font-weight:500;" dir="auto">${savedQueryName}</td>
    </tr>
    </#if>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">${msgFormatLabel}</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;font-weight:500;">${formatLabel}</td>
    </tr>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">${msgRowsLabel}</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;font-weight:500;">${rowCountFormatted}</td>
    </tr>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">${msgSizeLabel}</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;font-weight:500;">${byteSizeFormatted}</td>
    </tr>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">${msgGeneratedAtLabel}</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;">${generatedAtDisplay} (${timezone})</td>
    </tr>
    <tr>
      <td style="padding:8px 0;color:#64748b;width:140px;">${msgExpiresAtLabel}</td>
      <td style="padding:8px 0;color:#0f172a;">${expiresAtDisplay} (${timezone})</td>
    </tr>
  </table>

  <table role="presentation" cellpadding="0" cellspacing="0" style="margin:0 0 14px 0;">
    <tr>
      <td style="border-radius:8px;background-color:#2563eb;">
        <a href="${appBaseUrl}/?download=${reportId}" style="display:inline-block;padding:12px 20px;font-size:14px;font-weight:600;color:#ffffff;text-decoration:none;border-radius:8px;">${msgDownloadReport}</a>
      </td>
    </tr>
  </table>

  <p style="margin:0;font-size:12px;line-height:1.5;color:#64748b;word-break:break-all;">
    ${msgCopyLinkHint}<br>
    <a href="${appBaseUrl}/?download=${reportId}" style="color:#2563eb;text-decoration:underline;">${appBaseUrl}/?download=${reportId}</a>
  </p>
</@layout.emailLayout>

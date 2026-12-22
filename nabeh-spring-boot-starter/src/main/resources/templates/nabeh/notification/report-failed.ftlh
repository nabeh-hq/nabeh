<#import "_layout.ftlh" as layout>
<@layout.emailLayout
  statusLabel=msgStatusFailed
  badgeColor="#991b1b"
  badgeBg="#fee2e2"
  appBaseUrl=appBaseUrl
  footerNote=msgFailedFooter>

  <h1 style="margin:0 0 8px 0;font-size:20px;line-height:1.3;color:#0f172a;" dir="auto">${scheduleName}</h1>
  <p style="margin:0 0 20px 0;font-size:14px;line-height:1.5;color:#475569;">${msgFailedLead}</p>

  <table role="presentation" cellpadding="0" cellspacing="0" width="100%" style="margin:0 0 20px 0;border-collapse:collapse;font-size:13px;">
    <#if savedQueryName?has_content>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">${msgQueryLabel}</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;font-weight:500;" dir="auto">${savedQueryName}</td>
    </tr>
    </#if>
    <#if formatLabel?has_content>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">${msgFormatLabel}</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;">${formatLabel}</td>
    </tr>
    </#if>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">${msgTimeLabel}</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;">${generatedAtDisplay} (${timezone})</td>
    </tr>
    <#if errorCode?has_content>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">${msgErrorCodeLabel}</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#991b1b;font-weight:600;">${errorCode}</td>
    </tr>
    </#if>
    <#if safeErrorMessage?has_content>
    <tr>
      <td style="padding:8px 0;color:#64748b;width:140px;">${msgDetailsLabel}</td>
      <td style="padding:8px 0;color:#0f172a;">${safeErrorMessage}</td>
    </tr>
    </#if>
  </table>

  <p style="margin:0 0 20px 0;font-size:13px;line-height:1.5;color:#475569;">
    ${msgFailedBody}
  </p>

  <table role="presentation" cellpadding="0" cellspacing="0">
    <tr>
      <td style="border-radius:8px;background-color:#0f172a;">
        <a href="${appBaseUrl}/" style="display:inline-block;padding:10px 18px;font-size:14px;font-weight:600;color:#ffffff;text-decoration:none;border-radius:8px;">${msgOpenNabeh}</a>
      </td>
    </tr>
  </table>
</@layout.emailLayout>

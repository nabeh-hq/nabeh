<#import "_layout.ftlh" as layout>
<@layout.emailLayout
  statusLabel="Failed"
  badgeColor="#991b1b"
  badgeBg="#fee2e2"
  appBaseUrl=appBaseUrl
  footerNote="Sign-in is required to inspect schedules and run history in Nabeh.">

  <h1 style="margin:0 0 8px 0;font-size:20px;line-height:1.3;color:#0f172a;" dir="auto">${scheduleName}</h1>
  <p style="margin:0 0 20px 0;font-size:14px;line-height:1.5;color:#475569;">A scheduled report run failed to complete.</p>

  <table role="presentation" cellpadding="0" cellspacing="0" width="100%" style="margin:0 0 20px 0;border-collapse:collapse;font-size:13px;">
    <#if savedQueryName?has_content>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">Saved query</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;font-weight:500;" dir="auto">${savedQueryName}</td>
    </tr>
    </#if>
    <#if formatLabel?has_content>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">Format</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;">${formatLabel}</td>
    </tr>
    </#if>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">Time</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;">${generatedAtDisplay} (${timezone})</td>
    </tr>
    <#if errorCode?has_content>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">Error code</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#991b1b;font-weight:600;">${errorCode}</td>
    </tr>
    </#if>
    <#if safeErrorMessage?has_content>
    <tr>
      <td style="padding:8px 0;color:#64748b;width:140px;">Details</td>
      <td style="padding:8px 0;color:#0f172a;">${safeErrorMessage}</td>
    </tr>
    </#if>
  </table>

  <p style="margin:0 0 20px 0;font-size:13px;line-height:1.5;color:#475569;">
    Open Nabeh and review the saved query or schedule run history before the next scheduled slot.
  </p>

  <table role="presentation" cellpadding="0" cellspacing="0">
    <tr>
      <td style="border-radius:8px;background-color:#0f172a;">
        <a href="${appBaseUrl}/" style="display:inline-block;padding:10px 18px;font-size:14px;font-weight:600;color:#ffffff;text-decoration:none;border-radius:8px;">Open Nabeh</a>
      </td>
    </tr>
  </table>
</@layout.emailLayout>

<#import "_layout.ftlh" as layout>
<@layout.emailLayout
  statusLabel="Paused"
  badgeColor="#92400e"
  badgeBg="#fef3c7"
  appBaseUrl=appBaseUrl
  footerNote="Sign-in is required to update or re-enable this schedule in Nabeh.">

  <h1 style="margin:0 0 8px 0;font-size:20px;line-height:1.3;color:#0f172a;" dir="auto">${scheduleName}</h1>
  <p style="margin:0 0 20px 0;font-size:14px;line-height:1.5;color:#475569;">This schedule was automatically paused and will not run again until you review and re-enable it.</p>

  <table role="presentation" cellpadding="0" cellspacing="0" width="100%" style="margin:0 0 20px 0;border-collapse:collapse;font-size:13px;">
    <#if savedQueryName?has_content>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">Saved query</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;font-weight:500;" dir="auto">${savedQueryName}</td>
    </tr>
    </#if>
    <#if pausedReason?has_content>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">Pause reason</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#92400e;font-weight:600;">${pausedReason}</td>
    </tr>
    </#if>
    <#if errorCode?has_content>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">Error code</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;">${errorCode}</td>
    </tr>
    </#if>
    <#if safeErrorMessage?has_content>
    <tr>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#64748b;width:140px;">Details</td>
      <td style="padding:8px 0;border-bottom:1px solid #f1f5f9;color:#0f172a;">${safeErrorMessage}</td>
    </tr>
    </#if>
    <tr>
      <td style="padding:8px 0;color:#64748b;width:140px;">Paused at</td>
      <td style="padding:8px 0;color:#0f172a;">${generatedAtDisplay} (${timezone})</td>
    </tr>
  </table>

  <p style="margin:0 0 20px 0;font-size:13px;line-height:1.5;color:#475569;">
    Open Nabeh to fix the underlying saved query or schedule configuration, then turn the schedule back on.
  </p>

  <table role="presentation" cellpadding="0" cellspacing="0">
    <tr>
      <td style="border-radius:8px;background-color:#0f172a;">
        <a href="${appBaseUrl}/" style="display:inline-block;padding:10px 18px;font-size:14px;font-weight:600;color:#ffffff;text-decoration:none;border-radius:8px;">Open Nabeh</a>
      </td>
    </tr>
  </table>
</@layout.emailLayout>

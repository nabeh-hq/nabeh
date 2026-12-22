<#macro emailLayout statusLabel badgeColor badgeBg appBaseUrl footerNote>
<!DOCTYPE html>
<html lang="${locale}" dir="${direction}">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <title>${msgTitle}</title>
</head>
<body dir="${direction}" style="margin:0;padding:0;background-color:#f4f6fb;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;color:#0f172a;">
  <table role="presentation" cellpadding="0" cellspacing="0" width="100%" style="background-color:#f4f6fb;padding:24px 12px;">
    <tr>
      <td align="center">
        <table role="presentation" cellpadding="0" cellspacing="0" width="600" style="max-width:600px;width:100%;background-color:#ffffff;border:1px solid #e2e8f0;border-radius:12px;overflow:hidden;">
          <tr>
            <td style="padding:20px 24px;border-bottom:1px solid #e2e8f0;background-color:#f8fafc;">
              <table role="presentation" cellpadding="0" cellspacing="0" width="100%">
                <tr>
                  <td style="font-size:16px;font-weight:700;color:#0f172a;">Nabeh</td>
                  <td align="${(direction == 'rtl')?then('left', 'right')}">
                    <span style="display:inline-block;padding:4px 10px;border-radius:999px;font-size:12px;font-weight:600;color:${badgeColor};background-color:${badgeBg};">${statusLabel}</span>
                  </td>
                </tr>
              </table>
            </td>
          </tr>
          <tr>
            <td style="padding:24px;">
              <#nested>
            </td>
          </tr>
          <tr>
            <td style="padding:16px 24px;border-top:1px solid #e2e8f0;background-color:#f8fafc;font-size:12px;line-height:1.5;color:#64748b;">
              <p style="margin:0 0 8px 0;">${footerNote}</p>
              <p style="margin:0;">
                <a href="${appBaseUrl}/" style="color:#2563eb;text-decoration:underline;">${msgOpenNabeh}</a>
              </p>
            </td>
          </tr>
        </table>
      </td>
    </tr>
  </table>
</body>
</html>
</#macro>

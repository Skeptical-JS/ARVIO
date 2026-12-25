// The whole login page as one string: middleware serves it in place of any page a visitor
// may not see, so it must not need a script, style or image that is itself behind the login.
export type LoginNotice = "failed" | "limited" | null;

const NOTICES = {
  failed: "That password isn't right.",
  limited: "Too many wrong passwords. Wait 15 minutes and try again."
} as const;

export function loginPage(notice: LoginNotice) {
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow">
<title>ARVIO</title>
<style>
:root { color-scheme: dark; }
* { box-sizing: border-box; }
body { margin: 0; min-height: 100vh; display: grid; place-items: center; padding: 24px; background: #000; color: #fff; font: 16px/1.5 system-ui, sans-serif; }
form { width: 100%; max-width: 360px; display: grid; gap: 14px; }
h1 { margin: 0; font-size: 24px; }
p { margin: 0; color: #b8b8b8; }
.error { color: #ff8a80; }
input, button { width: 100%; padding: 13px 14px; border-radius: 10px; font: inherit; }
input { border: 1px solid #555; background: #161616; color: #fff; }
button { border: 0; background: #fff; color: #000; font-weight: 600; cursor: pointer; }
input:focus-visible, button:focus-visible { outline: 3px solid #7ab7ff; outline-offset: 2px; }
</style>
</head>
<body>
<form method="post" action="/api/login">
<h1>ARVIO</h1>
<label for="password">Enter this server's password</label>
${notice ? `<p class="error" role="alert">${NOTICES[notice]}</p>\n` : ""}<input type="text" name="username" value="arvio" autocomplete="username" hidden>
<input id="password" name="password" type="password" autocomplete="current-password" required autofocus>
<button type="submit">Sign in</button>
</form>
</body>
</html>`;
}

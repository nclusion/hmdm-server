import { createServer, type Server } from 'node:http';

// A tiny stand-in for the admin portal. It serves the sign-in form and
// answers every other path with 404, unless the request asks for 500.
export async function startMockServer(): Promise<{ baseUrl: string; close(): Promise<void> }> {
  const server: Server = createServer((request, response) => {
    const url = new URL(request.url ?? '/', 'http://127.0.0.1');
    if (url.pathname === '/') {
      response.writeHead(200, { 'content-type': 'text/html; charset=utf-8' });
      response.end(signInPage(url.searchParams.get('case')));
      return;
    }
    const status = url.searchParams.get('status') === '500' ? 500 : 404;
    response.writeHead(status, { 'content-type': 'text/plain; charset=utf-8' });
    response.end('missing');
  });

  await new Promise<void>((resolve) => {
    server.listen(0, '127.0.0.1', () => resolve());
  });
  const address = server.address();
  if (address === null || typeof address === 'string') {
    throw new Error('mock server has no port');
  }
  return {
    baseUrl: `http://127.0.0.1:${address.port}/`,
    close: () =>
      new Promise((resolve, reject) => {
        server.close((error) => (error ? reject(error) : resolve()));
      }),
  };
}

function signInPage(testCase: string | null): string {
  const action = actionFor(testCase);
  return `<!DOCTYPE html>
<html>
<body>
<input id="username">
<input id="password">
<button type="submit">Sign in</button>
<script>
${action}
</script>
</body>
</html>`;
}

function actionFor(testCase: string | null): string {
  const locale = '/app/components/plugins/xtra/i18n/tr_TR.json';
  const italian = '/app/components/plugins/xtra/i18n/it_IT.json';
  switch (testCase) {
    case 'it':
      return xhr(italian);
    case 'script':
      return `document.body.appendChild(Object.assign(document.createElement('script'), { src: '/app/missing.js' }));`;
    case 'style':
      return `document.head.appendChild(Object.assign(document.createElement('link'), { rel: 'stylesheet', href: '/app/missing.css' }));`;
    case 'rest':
      return xhr('/rest/private/users/current');
    case 'locale-500':
      return xhr(`${locale}?status=500`);
    case 'other':
      return `console.error('database is down');`;
    case 'rejection':
      return `${xhr(locale)}
        Promise.reject(new Error('Possibly unhandled rejection: {"status":404,"config":{"url":"${locale}"}}'));`;
    case 'rejection-rest':
      return `Promise.reject(new Error('Possibly unhandled rejection: {"status":404,"config":{"url":"/rest/private/users/current"}}'));`;
    case 'rejection-500':
      return `Promise.reject(new Error('Possibly unhandled rejection: {"status":500,"config":{"url":"${locale}"}}'));`;
    default:
      return xhr(locale);
  }
}

function xhr(url: string): string {
  return `var xhr = new XMLHttpRequest(); xhr.open('GET', '${url}'); xhr.send();`;
}

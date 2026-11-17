import { Browser } from 'ego-browser';
const b = new Browser();
await b.open();
const page = await b.newPage();
await page.goto('file:///C:/Repos/sports-world-campus-analysis/design/mockup-run-screen.html');
await page.waitForTimeout(500);
await page.screenshot({ path: 'design/screenshot-run.png', fullPage: true });
await b.close();

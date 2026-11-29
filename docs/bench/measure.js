// Si 网页渲染基准 · CDP 驱动（零依赖，需 Node 18+ 自带 WebSocket）
//
// 用法：
//   1) 仓库根目录起静态服务： python3 -m http.server 8899 --bind 127.0.0.1
//   2) 起一个带调试端口的无头 Chromium：
//      chrome --headless=new --no-sandbox --remote-debugging-port=9333 \
//             --user-data-dir=/tmp/si-bench about:blank
//   3) node docs/bench/measure.js
//
// 输出：全量重建 30 / 100 / 300 条、4× CPU 降频、增量追加 1 条、滚动帧间隔。

const PORT = process.env.CDP_PORT || 9333;
const TARGET = process.env.BENCH_URL || 'http://127.0.0.1:8899/docs/bench/bench.html';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function connect() {
	const list = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
	const tab = list.find((t) => t.type === 'page');
	if (!tab) throw new Error('没有可用的 page 目标');
	const ws = new WebSocket(tab.webSocketDebuggerUrl);
	await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
	let id = 0;
	const pending = new Map();
	ws.addEventListener('message', (ev) => {
		const msg = JSON.parse(ev.data);
		if (msg.id && pending.has(msg.id)) { pending.get(msg.id)(msg); pending.delete(msg.id); }
	});
	return (method, params = {}) => new Promise((resolve) => {
		const mid = ++id;
		pending.set(mid, resolve);
		ws.send(JSON.stringify({ id: mid, method, params }));
	});
}

async function evalJs(send, expr) {
	const r = await send('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true });
	if (!r.result) throw new Error('无返回：' + JSON.stringify(r).slice(0, 200));
	if (r.result.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 300));
	return r.result.result.value;
}

const MEDIAN = `function(n){var r=[],i;for(i=0;i<6;i++)r.push(BENCH.timeRender(n));
  var t=r.map(function(x){return x.total;}).sort(function(a,b){return a-b;});
  return {median:t[3],min:t[0],max:t[5],nodes:BENCH.count()};}`;

(async () => {
	const send = await connect();
	await send('Page.enable');
	await send('Runtime.enable');
	await send('Page.navigate', { url: TARGET });
	await sleep(1800);

	const out = { url: TARGET };
	out.ready = await evalJs(send, 'document.readyState + "|" + typeof BENCH');
	await evalJs(send, 'BENCH.plainAvatar(); BENCH.noblur(false); BENCH.timeRender(30);');

	out.full = {};
	for (const n of [30, 100, 300]) {
		out.full[n] = await evalJs(send, `(function(){var m=${MEDIAN};return m(${n});})()`);
	}

	// 增量追加一条（目标实现：只插一个节点）
	out.append1 = await evalJs(send, `(function(){
    BENCH.timeRender(300);
    var host=document.getElementById('feedList'), runs=[];
    for(var k=0;k<20;k++){
      var t0=performance.now();
      var d=document.createElement('div');
      d.innerHTML=chatItemHtml(k);
      host.appendChild(d.firstChild);
      host.scrollHeight;
      runs.push(performance.now()-t0);
      if(host.children.length>320) host.removeChild(host.firstChild);
    }
    runs.sort(function(a,b){return a-b;});
    return {median:+runs[10].toFixed(2), max:+runs[19].toFixed(2)};
  })()`);

	// 4× CPU 降频 ≈ 中端手机
	await send('Emulation.setCPUThrottlingRate', { rate: 4 });
	out.cpu4x = { full300: await evalJs(send, `(function(){var m=${MEDIAN};return m(300);})()`) };
	out.cpu4x.append1 = out.append1 && await evalJs(send, `(function(){
    BENCH.timeRender(300);
    var host=document.getElementById('feedList'), runs=[];
    for(var k=0;k<20;k++){
      var t0=performance.now();
      var d=document.createElement('div'); d.innerHTML=chatItemHtml(k); host.appendChild(d.firstChild);
      host.scrollHeight; runs.push(performance.now()-t0);
      if(host.children.length>320) host.removeChild(host.firstChild);
    }
    runs.sort(function(a,b){return a-b;});
    return {median:+runs[10].toFixed(2), max:+runs[19].toFixed(2)};
  })()`);
	await send('Emulation.setCPUThrottlingRate', { rate: 1 });

	// 滚动流畅度：300 条 + 毛玻璃
	out.scroll300 = await evalJs(send,
		'new Promise(function(res){BENCH.timeRender(300);BENCH.noblur(false);BENCH.scrollFrames(function(x){res(x)})})');

	console.log(JSON.stringify(out, null, 2));
	process.exit(0);
})().catch((e) => { console.error('ERR ' + e.message); process.exit(1); });

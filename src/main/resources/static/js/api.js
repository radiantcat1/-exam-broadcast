/* 后端接口封装：统一拆 ApiResponse {success,message,data} */
(function (global) {
  'use strict';

  async function request(path, options) {
    const opt = Object.assign({ method: 'GET', headers: {} }, options || {});
    if (opt.body !== undefined && typeof opt.body !== 'string') {
      opt.headers['Content-Type'] = 'application/json';
      opt.body = JSON.stringify(opt.body);
    }
    let res;
    try {
      res = await fetch('/api' + path, opt);
    } catch (e) {
      throw new Error('连不上后端服务，请确认 start.bat 正在运行');
    }
    if (!res.ok) throw new Error('HTTP ' + res.status + ' ' + res.statusText);
    let json;
    try { json = await res.json(); }
    catch (e) { throw new Error('返回内容不是 JSON'); }
    if (!json.success) throw new Error(json.message || '请求失败');
    return json.data;
  }

  const get = (path) => request(path);
  const post = (path, body) => request(path, { method: 'POST', body: body === undefined ? {} : body });

  global.Api = {
    /* 系统 */
    status: () => get('/system/status'),
    pause: () => post('/system/pause'),
    resume: () => post('/system/resume'),
    emergency: (wavPath) => post('/system/emergency', { wav_path: wavPath || '' }),
    events: (since, limit) => get('/system/events?since=' + (since || 0) + '&limit=' + (limit || 100)),
    /* SSE 直播流：EventSource 重连会自动带 Last-Event-ID，首次用 since 指定续传起点 */
    eventsStreamUrl: (since) => '/api/system/events/stream?since=' + (since || 0),
    tick: () => post('/system/tick'),

    /* 自检 */
    preflight: () => get('/preflight'),
    ack: (key, value) => post('/preflight/ack', { key: key, acknowledged: !!value }),
    resetPreflight: () => post('/preflight/reset'),

    /* 日程 / 节点 */
    collections: () => get('/collections'),
    createCollection: (name, duration) => post('/collections', { name: name, duration_min: duration }),
    createNode: (body) => post('/nodes', body),
    schedules: () => get('/schedules'),
    createSchedule: (body) => post('/schedules', body),
    states: (id) => get('/schedules/' + id + '/states'),
    nodes: (id) => get('/schedules/' + id + '/nodes'),
    regenerate: (id) => post('/schedules/' + id + '/regenerate'),
    fire: (id) => post('/states/' + id + '/fire'),
    skip: (id) => post('/states/' + id + '/skip'),
    report: (id, ok, message, result) => {
      const body = { ok: !!ok, message: message || '' };
      if (result) body.result = result;
      return post('/states/' + id + '/report', body);
    },
    lateSeconds: () => get('/settings/late-seconds'),
    setLateSeconds: (value) => post('/settings/late-seconds', { value: value }),

    /* 素材 / 日志 */
    media: () => get('/media'),
    addMedia: (name, filePath) => post('/media', { name: name, file_path: filePath }),
    approve: (id, approved) => post('/media/' + id + '/approve?approved=' + (approved ? 'true' : 'false')),
    generateBeep: (name, seconds) => post('/media/generate-beep', { name: name, seconds: seconds }),
    streamUrl: (id) => '/api/media/' + id + '/stream',
    logs: (days, status) => get('/logs?days=' + days + '&status=' + encodeURIComponent(status)),

    /* 考场终端 agent */
    agents: () => get('/agents')
  };
})(window);

// ---------------------------------------------------------------------------------------------
// 모든 화면 공통 조작 규칙
//  1. 지우기 같은 되돌릴 수 없는 동작은 data-confirm 으로 한 번 묻는다
//  2. 폼을 보내면 버튼을 잠가 두 번 보내지 않게 한다 (data-busy 가 있으면 진행 문구로 바꾼다)
//  3. 글상자에서 Ctrl+Enter (macOS ⌘+Enter) 로 그 폼을 보낸다. 한 줄 입력칸은 Enter 로 보낸다
//  4. 주소의 #이름 이 접힌 영역(details)을 가리키면 펼친다
// ---------------------------------------------------------------------------------------------
document.addEventListener('submit', (e) => {
    const form = e.target;
    // 버튼마다 다른 확인 문구가 필요하면 버튼에 data-confirm (합치기·다시 요약처럼 되돌리기 어려운 것)
    const msg = (e.submitter && e.submitter.getAttribute('data-confirm')) || form.getAttribute('data-confirm');
    if (msg && !window.confirm(msg)) {
        e.preventDefault();
        return;
    }
    if (e.defaultPrevented) return; // AI 비서처럼 스스로 처리하는 폼
    if (form.dataset.sending) { // 이미 보내는 중
        e.preventDefault();
        return;
    }
    form.dataset.sending = '1';
    const busy = form.getAttribute('data-busy');
    // 누른 버튼의 name/value 가 함께 전송된 뒤에 잠근다 (곧바로 잠그면 값이 빠진다)
    setTimeout(() => {
        form.querySelectorAll('button[type=submit], button:not([type])').forEach((btn) => {
            btn.disabled = true;
            if (busy && (btn === e.submitter || !e.submitter)) {
                btn.dataset.label = btn.textContent;
                btn.textContent = busy;
                // 읽을 이름이 따로 있으면 진행 문구를 가리므로 잠시 치운다
                if (btn.hasAttribute('aria-label')) {
                    btn.dataset.name = btn.getAttribute('aria-label');
                    btn.removeAttribute('aria-label');
                }
            }
        });
    }, 0);
});

// 뒤로 가기로 돌아왔을 때 잠긴 버튼을 풀어 둔다
window.addEventListener('pageshow', unlockForms);
function unlockForms() {
    document.querySelectorAll('form[data-sending]').forEach((f) => {
        delete f.dataset.sending;
        f.querySelectorAll('button[disabled]').forEach((b) => {
            b.disabled = false;
            if (b.dataset.label) b.textContent = b.dataset.label;
            if (b.dataset.name) b.setAttribute('aria-label', b.dataset.name);
        });
    });
    document.querySelectorAll('form[data-selection]').forEach(updateSelection);
}

document.addEventListener('keydown', (e) => {
    const t = e.target;
    if (e.key === 'Enter' && (e.ctrlKey || e.metaKey) && t.tagName === 'TEXTAREA' && t.form && t.id !== 'question') {
        e.preventDefault();
        t.form.requestSubmit();
    }
});

// 글상자에 마우스를 올리면 단축키를 알려 준다
document.querySelectorAll('form textarea').forEach((t) => {
    if (!t.title) t.title = /Mac|iPhone|iPad/.test(navigator.platform) ? '⌘+Enter 로 보내기' : 'Ctrl+Enter 로 보내기';
});

function openHashTarget() {
    if (!location.hash) return;
    let el = null;
    try { el = document.querySelector(location.hash); } catch (e) { return; }
    for (let n = el; n; n = n.parentElement) if (n.tagName === 'DETAILS') n.open = true;
    if (el) el.scrollIntoView({block: 'start'});
}
window.addEventListener('hashchange', openHashTarget);
openHashTarget();

// 좁은 화면에서는 메뉴를 옆으로 민다: 지금 메뉴가 가려져 있으면 보이는 곳까지 민다
(function () {
    const on = document.querySelector('.topbar nav a.on');
    if (on) on.parentElement.scrollLeft = on.offsetLeft - on.parentElement.offsetLeft - 40;
})();

// 화면 테마 (시스템·밝게·어둡게): 서버 설정에 저장해 모든 화면·브라우저에 같게. 새로고침 없이 바꾸고 색이 부드럽게 넘어간다
(function () {
    const form = document.querySelector('form.theme-switch');
    if (!form) return;
    const reduceMotion = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    function apply(theme) {
        const root = document.documentElement;
        if (!reduceMotion) {
            root.classList.add('theme-anim');
            setTimeout(() => root.classList.remove('theme-anim'), 300);
        }
        root.setAttribute('data-theme', theme);
        form.querySelectorAll('button[name=theme]').forEach((b) => b.setAttribute('aria-pressed', String(b.value === theme)));
    }
    form.addEventListener('submit', async (e) => {
        e.preventDefault(); // 공통 submit 처리(버튼 잠금)는 건너뛴다
        const btn = e.submitter;
        if (!btn || btn.getAttribute('aria-pressed') === 'true') return;
        const before = document.documentElement.getAttribute('data-theme') || 'system';
        apply(btn.value); // 먼저 바꿔 보여 주고
        try {
            const res = await fetch(form.action, {
                method: 'POST',
                headers: {'X-Requested-With': 'fetch', 'Content-Type': 'application/x-www-form-urlencoded'},
                body: new URLSearchParams({theme: btn.value}),
            });
            if (!res.ok) throw new Error(String(res.status));
        } catch (err) {
            apply(before); // 저장하지 못했으면 되돌리고 알린다 (다음 화면에서 달라지지 않게)
            const box = document.getElementById('jobs');
            if (box) box.insertAdjacentHTML('afterbegin', '<div class="job bad"><b>테마를 저장하지 못했습니다</b> <span class="muted">프로그램이 꺼져 있지 않은지 확인하세요</span></div>');
        }
    });
})();

// '이전 화면' 링크: 이전 기록이 있으면 돌아가고, 없으면 링크 주소로
document.querySelectorAll('[data-back]').forEach((a) => a.addEventListener('click', (e) => {
    if (history.length > 1) {
        e.preventDefault();
        history.back();
    }
}));

// AI 비서 채팅
(function () {
    const form = document.getElementById('ask-form');
    if (!form) return;
    const chat = document.getElementById('chat');
    const input = document.getElementById('question');
    const scrollDown = () => { chat.scrollTop = chat.scrollHeight; };
    scrollDown();

    function bubble(cls, html, text) {
        const empty = chat.querySelector('.empty');
        if (empty) empty.remove();
        const div = document.createElement('div');
        div.className = 'msg ' + cls;
        if (html != null) div.innerHTML = html; else div.textContent = text;
        chat.appendChild(div);
        scrollDown();
        return div;
    }

    document.querySelectorAll('[data-prompt]').forEach((b) => {
        b.addEventListener('click', () => {
            input.value = b.getAttribute('data-prompt');
            input.focus();
        });
    });

    input.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) form.requestSubmit();
    });

    form.addEventListener('submit', async (e) => {
        e.preventDefault();
        const question = input.value.trim();
        if (!question) return;
        const btn = form.querySelector('button[type=submit]');
        btn.disabled = true;
        bubble('user', null, question);
        input.value = '';
        const wait = bubble('assistant thinking', null, '자료를 살펴보는 중… (모델에 따라 수십 초 걸릴 수 있어요)');
        try {
            const res = await fetch('/api/assistant/ask', {
                method: 'POST',
                headers: {'Content-Type': 'application/json'},
                body: JSON.stringify({
                    question,
                    from: document.getElementById('from').value,
                    to: document.getElementById('to').value
                })
            });
            const data = await res.json();
            wait.remove();
            if (!res.ok) bubble('assistant', null, '오류: ' + (data.error || res.status));
            else bubble('assistant', data.html);
        } catch (err) {
            wait.remove();
            bubble('assistant', null, '오류: ' + err);
        } finally {
            btn.disabled = false;
        }
    });
})();

// 문서 Markdown 복사
document.querySelectorAll('[data-copy]').forEach((b) => {
    b.addEventListener('click', async () => {
        const el = document.getElementById(b.getAttribute('data-copy'));
        await navigator.clipboard.writeText(el.value || el.textContent);
        const t = b.textContent;
        b.textContent = '복사했어요';
        setTimeout(() => (b.textContent = t), 1500);
    });
});

// 제출용으로 복사: 근거 번호를 빼고 서식(제목·굵게·표)을 함께 넣는다. 서식을 못 넣는 브라우저에서는 글만
document.querySelectorAll('[data-copy-clean]').forEach((b) => {
    b.addEventListener('click', async () => {
        const body = document.getElementById(b.getAttribute('data-copy-clean')).cloneNode(true);
        body.querySelectorAll('.ref').forEach((r) => r.remove());
        // 붙여 넣는 쪽에는 이 화면의 스타일이 없다: 표에 선이 보이게
        body.querySelectorAll('table').forEach((t) => { t.border = '1'; t.style.borderCollapse = 'collapse'; });
        const probe = document.createElement('div');   // innerText 는 화면에 붙어 있어야 줄을 나눈다
        probe.style.cssText = 'position:fixed;left:-9999px;width:800px';
        probe.append(body);
        document.body.append(probe);
        const text = body.innerText.trim();
        probe.remove();
        try {
            await navigator.clipboard.write([new ClipboardItem({
                'text/html': new Blob([body.innerHTML], { type: 'text/html' }),
                'text/plain': new Blob([text], { type: 'text/plain' }),
            })]);
        } catch (e) {
            await navigator.clipboard.writeText(text);
        }
        const t = b.textContent;
        b.textContent = '복사했어요';
        setTimeout(() => (b.textContent = t), 1500);
    });
});

// 체크박스는 form 속성으로 다른 곳의 폼에 붙을 수 있어, 폼 안쪽이 아니라 form.elements 에서 찾는다
function boxesOf(form, name) {
    return [...form.elements].filter((c) => c.type === 'checkbox' && c.name === name);
}

// '모두 선택' 체크박스: data-check-all="paths" → 같은 폼의 name=paths 체크박스 중 지금 보이는 것
document.querySelectorAll('[data-check-all]').forEach((all) => {
    all.addEventListener('change', () => {
        boxesOf(all.form, all.getAttribute('data-check-all')).forEach((c) => {
            if (!c.disabled && c.offsetParent) c.checked = all.checked;
        });
        updateSelection(all.form);
    });
});

// 고른 개수에 따라 버튼을 켜고 끈다: <form data-selection="ids"> 와 data-min-selected="2" 버튼, data-selected-count 표시
function updateSelection(form) {
    const boxes = boxesOf(form, form.getAttribute('data-selection'));
    const n = boxes.filter((c) => c.checked).length;
    form.querySelectorAll('[data-selected-count]').forEach((el) => (el.textContent = n ? n + '개 고름' : form.getAttribute('data-selection-empty')));
    form.querySelectorAll('[data-min-selected]').forEach((b) => {
        b.disabled = n < Number(b.getAttribute('data-min-selected'));
    });
    form.querySelectorAll('[data-check-all]').forEach((all) => {
        const usable = boxes.filter((c) => !c.disabled && c.offsetParent), on = usable.filter((c) => c.checked).length;
        all.checked = usable.length > 0 && on === usable.length;
        all.indeterminate = on > 0 && on < usable.length;
    });
}
document.querySelectorAll('form[data-selection]').forEach(updateSelection);
document.addEventListener('change', (e) => {
    if (e.target.form && e.target.form.hasAttribute('data-selection')) updateSelection(e.target.form);
});

// 표를 바로 거르기: data-filter="표 id" 입력칸. 고른 것은 거르는 동안에도 그대로 남는다
document.querySelectorAll('[data-filter]').forEach((input) => {
    input.addEventListener('input', () => {
        const q = input.value.trim().toLowerCase();
        document.querySelectorAll('#' + input.getAttribute('data-filter') + ' tbody tr').forEach((tr) => {
            tr.hidden = !tr.textContent.toLowerCase().includes(q);
        });
        if (input.form) updateSelection(input.form);
    });
    input.addEventListener('keydown', (e) => { if (e.key === 'Enter') e.preventDefault(); }); // 거르다가 등록되지 않게
});

// 적던 내용을 저장하지 않고 다른 화면으로 넘어가면 브라우저가 한 번 묻는다
document.querySelectorAll('form[data-guard]').forEach((form) => {
    window.addEventListener('beforeunload', (e) => {
        if (!form.dataset.sending && [...form.querySelectorAll('textarea, input[type=text]')].some((t) => t.value.trim() !== t.defaultValue.trim())) {
            e.preventDefault();
            setTimeout(unlockForms, 300); // '머무르기'를 골랐을 때만 실행된다: 누른 버튼을 다시 쓸 수 있게
        }
    });
});

// 화면 위쪽 진행 표시 + '지금 상태' 숫자 실시간 갱신 (모든 화면 공통)
//  - 백그라운드 작업(/api/jobs)과 자동 분석 상태(/api/status)를 함께 묻는다
//  - 무언가 진행 중이면 3초, 아니면 15초마다. 탭이 안 보일 때는 묻지 않고, 다시 보이면 바로 묻는다
//  - data-live="키" 가 붙은 요소는 /api/status 의 그 값으로 바뀐다 (새로고침 없이)
(function () {
    const box = document.getElementById('jobs');
    if (!box) return;
    function sessionStorageGet(k) { try { return sessionStorage.getItem(k); } catch (e) { return null; } }
    function sessionStorageSet(k, v) { try { sessionStorage.setItem(k, v); } catch (e) { /* 무시 */ } }
    const seenDone = new Set(JSON.parse(sessionStorageGet('jobs-dismissed') || '[]'));
    function esc(s) { return String(s == null ? '' : s).replace(/[&<>"]/g, (c) => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;'}[c])); }
    async function getJson(url) {
        try {
            const res = await fetch(url, {cache: 'no-store'});
            return res.ok ? await res.json() : null;
        } catch (e) {
            return null; // 서버가 꺼졌으면 조용히
        }
    }

    const lastStatus = {};
    let baselineDone = null; // 이 화면을 연 뒤 새로 분석된 커밋 수를 세기 위한 기준
    let timer = null;

    function applyStatus(st) {
        document.querySelectorAll('[data-live]').forEach((el) => {
            const k = el.getAttribute('data-live');
            if (!(k in st)) return;
            // 바뀐 것만 쓴다: 화면 낭독기가 15초마다 같은 상태를 다시 읽지 않게
            if (el.textContent !== String(st[k])) el.textContent = st[k];
            if (el.hasAttribute('data-live-hide-empty')) el.hidden = !st[k];
        });
        document.querySelectorAll('[data-live-auto]').forEach((el) => { el.dataset.level = st.autoLevel; });
        document.querySelectorAll('[data-live-meter]').forEach((el) => {
            const pct = st.autoLimit > 0 ? Math.min(100, Math.round(st.autoToday * 100 / st.autoLimit)) : 0;
            el.style.width = pct + '%';
            el.classList.toggle('full', st.autoLimit > 0 && st.autoToday >= st.autoLimit);
        });
        document.querySelectorAll('[data-live-pause]').forEach((f) => {
            const input = f.querySelector('input[name=paused]');
            const btn = f.querySelector('button');
            if (input) input.value = String(!st.paused);
            if (btn && !btn.disabled) {
                btn.textContent = st.paused ? '지금 다시 시작' : '오늘은 쉬기';
                btn.classList.toggle('primary', st.paused);
            }
        });
        document.querySelectorAll('[data-live-analysis]').forEach((el) => {
            el.textContent = st.analyzing ? '지금 분석하는 중…'
                : (st.lastAnalyzedAt ? '마지막 분석 ' + st.lastAnalyzedAt : '아직 분석한 커밋이 없습니다');
        });
    }

    function statusRows(st) {
        const rows = [];
        if (st.analyzing) {
            rows.push('<div class="job run"><b>자동 분석</b> · 진행 중 <span class="muted">남은 커밋 ' + st.pending + '개</span></div>');
        }
        if (baselineDone === null) baselineDone = st.done;
        const fresh = st.done - baselineDone;
        if (fresh > 0 && location.pathname === '/timeline') {
            rows.push('<div class="job ok"><b>새로 분석된 커밋 ' + fresh + '개</b>' +
                ' <a style="margin-left:8px" href="' + esc(location.pathname + location.search) + '">새로 고침</a></div>');
        }
        return rows;
    }

    async function poll() {
        clearTimeout(timer);
        if (document.hidden) return; // 다시 보일 때 visibilitychange 가 부른다
        const [jobs, st] = await Promise.all([getJson('/api/jobs'), getJson('/api/status')]);
        const list = jobs || [];
        const shown = list.filter((j) => !seenDone.has(j.id));
        const jobRows = shown.map((j, i) => {
            const active = j.status === 'RUNNING' || j.status === 'QUEUED';
            const cls = j.status === 'FAILED' ? 'bad' : (active ? 'run' : 'ok');
            const steps = active && j.total > 1; // 한 번에 끝나는 일의 0/1 은 멈춘 것처럼 보인다
            const bar = steps ? '<div class="jobbar"><div style="width:' + j.percent + '%"></div></div>' : '';
            const state = j.status === 'QUEUED' ? '대기 중' : (active ? '진행 중' : (j.status === 'FAILED' ? '실패' : '완료'));
            const link = !active && j.resultUrl ? ' <a style="margin-left:8px" href="' + esc(j.resultUrl) + '">결과 보기</a>' : '';
            const close = active ? '' : ' <button type="button" class="link small" style="margin-left:8px" data-dismiss="' + j.id + '" aria-label="' + esc(j.label) +
                ' 알림 닫기 (' + (i + 1) + '번째)">닫기</button>';
            return '<div class="job ' + cls + '"><b>' + esc(j.label) + '</b> · ' + state +
                (steps ? ' (' + j.done + '/' + j.total + ')' : '') +
                (j.minutes > 0 ? ' · ' + j.minutes + '분째' : '') +
                ' <span class="muted">' + esc(j.message) + '</span>' + link + close + bar + '</div>';
        });
        if (st) applyStatus(st);
        box.innerHTML = (st ? statusRows(st) : []).concat(jobRows).join('');
        box.querySelectorAll('[data-dismiss]').forEach((b) => b.addEventListener('click', () => {
            seenDone.add(Number(b.getAttribute('data-dismiss')));
            sessionStorageSet('jobs-dismissed', JSON.stringify([...seenDone]));
            poll();
        }));
        // 목록 화면에 있는데 작업이 막 끝났으면 새로고침해서 결과를 보여 준다 (입력 중인 화면은 제외)
        let justFinished = false;
        list.forEach((j) => {
            const prev = lastStatus[j.id];
            if ((prev === 'RUNNING' || prev === 'QUEUED') && j.status === 'DONE') justFinished = true;
            lastStatus[j.id] = j.status;
        });
        if (justFinished && ['/work-items', '/documents', '/timeline', '/usage'].includes(location.pathname)) {
            location.reload();
            return;
        }
        // 저장소 목록은 펼쳐서 고치는 중이거나 고르는 중이면 그대로 둔다
        if (justFinished && location.pathname === '/repos' && !location.search.includes('discover=') &&
            !document.querySelector('.repo details[open], .repo input:checked')) {
            location.reload();
            return;
        }
        const busy = list.some((j) => j.status === 'RUNNING' || j.status === 'QUEUED') || (st && st.analyzing);
        timer = setTimeout(poll, busy ? 3000 : 15000);
    }
    document.addEventListener('visibilitychange', () => { if (!document.hidden) poll(); });
    poll();
})();

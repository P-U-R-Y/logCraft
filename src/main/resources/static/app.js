// ---------------------------------------------------------------------------------------------
// 모든 화면 공통 조작 규칙
//  1. 지우기 같은 되돌릴 수 없는 동작은 data-confirm 으로 한 번 묻는다
//  2. 폼을 보내면 버튼을 잠가 두 번 보내지 않게 한다 (data-busy 가 있으면 진행 문구로 바꾼다)
//  3. 글상자에서 Ctrl+Enter (macOS ⌘+Enter) 로 그 폼을 보낸다. 한 줄 입력칸은 Enter 로 보낸다
//  4. 주소의 #이름 이 접힌 영역(details)을 가리키면 펼친다
// ---------------------------------------------------------------------------------------------
document.addEventListener('submit', (e) => {
    const form = e.target;
    const msg = form.getAttribute('data-confirm');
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
            }
        });
    }, 0);
});

// 뒤로 가기로 돌아왔을 때 잠긴 버튼을 풀어 둔다
window.addEventListener('pageshow', () => {
    document.querySelectorAll('form[data-sending]').forEach((f) => {
        delete f.dataset.sending;
        f.querySelectorAll('button[disabled]').forEach((b) => {
            b.disabled = false;
            if (b.dataset.label) b.textContent = b.dataset.label;
        });
    });
});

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

// 표 머리의 '모두 선택' 체크박스: data-check-all="paths" → name=paths 인 체크박스 전체
document.querySelectorAll('[data-check-all]').forEach((all) => {
    all.addEventListener('change', () => {
        const name = all.getAttribute('data-check-all');
        all.closest('form').querySelectorAll('input[type=checkbox][name="' + name + '"]').forEach((c) => {
            if (!c.disabled) c.checked = all.checked;
        });
    });
});

// 백그라운드 작업 진행 표시 (모든 화면 위쪽). 진행 중인 게 있으면 2초마다, 없으면 15초마다 묻는다
(function () {
    const box = document.getElementById('jobs');
    if (!box) return;
    const seenDone = new Set(JSON.parse(sessionStorageGet('jobs-dismissed') || '[]'));
    function sessionStorageGet(k) { try { return sessionStorage.getItem(k); } catch (e) { return null; } }
    function sessionStorageSet(k, v) { try { sessionStorage.setItem(k, v); } catch (e) { /* 무시 */ } }
    function esc(s) { return String(s == null ? '' : s).replace(/[&<>"]/g, (c) => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;'}[c])); }

    const lastStatus = {};
    async function poll() {
        let jobs = [];
        try {
            const res = await fetch('/api/jobs');
            if (res.ok) jobs = await res.json();
        } catch (e) { /* 서버가 꺼졌으면 조용히 */ }
        const shown = jobs.filter((j) => !seenDone.has(j.id));
        box.innerHTML = shown.map((j) => {
            const active = j.status === 'RUNNING' || j.status === 'QUEUED';
            const cls = j.status === 'FAILED' ? 'bad' : (active ? 'run' : 'ok');
            const bar = active && j.total > 0 ? '<div class="jobbar"><div style="width:' + j.percent + '%"></div></div>' : '';
            const state = j.status === 'QUEUED' ? '대기 중' : (active ? '진행 중' : (j.status === 'FAILED' ? '실패' : '완료'));
            const link = !active && j.resultUrl ? ' <a style="margin-left:8px" href="' + esc(j.resultUrl) + '">결과 보기</a>' : '';
            const close = active ? '' : ' <button type="button" class="link small" style="margin-left:8px" data-dismiss="' + j.id + '">닫기</button>';
            return '<div class="job ' + cls + '"><b>' + esc(j.label) + '</b> · ' + state +
                (j.total > 0 && active ? ' (' + j.done + '/' + j.total + ')' : '') +
                ' <span class="muted">' + esc(j.message) + '</span>' + link + close + bar + '</div>';
        }).join('');
        box.querySelectorAll('[data-dismiss]').forEach((b) => b.addEventListener('click', () => {
            seenDone.add(Number(b.getAttribute('data-dismiss')));
            sessionStorageSet('jobs-dismissed', JSON.stringify([...seenDone]));
            poll();
        }));
        // 목록 화면에 있는데 작업이 막 끝났으면 새로고침해서 결과를 보여 준다 (입력 중인 화면은 제외)
        let justFinished = false;
        jobs.forEach((j) => {
            const prev = lastStatus[j.id];
            if ((prev === 'RUNNING' || prev === 'QUEUED') && j.status === 'DONE') justFinished = true;
            lastStatus[j.id] = j.status;
        });
        if (justFinished && ['/work-items', '/documents', '/timeline', '/usage'].includes(location.pathname)) {
            location.reload();
            return;
        }
        const anyActive = jobs.some((j) => j.status === 'RUNNING' || j.status === 'QUEUED');
        setTimeout(poll, anyActive ? 2000 : 15000);
    }
    poll();
})();

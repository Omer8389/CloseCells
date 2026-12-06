import { Session } from './session.mjs';
import { readSettings } from './protocol.mjs';

const element = id => document.getElementById(id);
const bridge = (op, value = null) => window.webkit.messageHandlers.closeCells.postMessage({ op, value });
const status = (message, error = false) => {
    element('status').textContent = message;
    element('status').classList.toggle('error', error);
};
const date = new Intl.DateTimeFormat('tr-TR', { dateStyle: 'short', timeStyle: 'short' });
const code = id => id.slice(0, 12).match(/.{4}/g).join('-');
let session, current = '', reviewing = null;

function page(name) {
    for (const id of ['home', 'chat', 'setup']) element(id).hidden = id !== name;
    if (name === 'setup') {
        element('name').value = session.state.profile;
        element('origin').value = session.state.settings?.origin ?? '';
        element('access').value = '';
        element('access').required = !session.state.settings;
        element('access').placeholder = session.state.settings ? 'Kayıtlı anahtar kullanılıyor' : '';
        element('code').textContent = `Cihaz doğrulama kodu ${code(session.identity.id)}`;
    }
    render();
}
function render() {
    if (!element('home').hidden) {
        const people = Object.values(session.state.people).sort((a, b) => a.name.localeCompare(b.name, 'tr'));
        const rows = people.map(person => {
            const item = document.createElement('li');
            const button = document.createElement('button');
            button.textContent = person.name;
            button.addEventListener('click', () => { current = person.id; page('chat'); });
            item.append(button);
            return item;
        });
        if (!rows.length) {
            const empty = document.createElement('li');
            empty.textContent = 'Henüz kişi yok. Davet paylaşarak bir kişi ekle.';
            rows.push(empty);
        }
        element('people').replaceChildren(...rows);
    }
    if (!element('chat').hidden) {
        element('peer').textContent = session.state.people[current].name;
        const messages = element('messages');
        const data = [...(session.state.messages[current] ?? [])].sort((a, b) => a.time - b.time);
        const fingerprint = JSON.stringify([current, data]);
        if (messages.dataset.visibleRows === fingerprint) return;
        messages.dataset.visibleRows = fingerprint;
        messages.replaceChildren(...data.map(message => {
            const row = document.createElement('li');
            row.className = message.outgoing ? 'message outgoing' : 'message';
            row.textContent = message.text;
            const time = document.createElement('small');
            let note = date.format(message.time);
            if (message.outgoing) note += message.delivered ? ' · Teslim edildi' : ' · Bekliyor';
            time.textContent = note;
            row.append(time);
            return row;
        }));
        messages.scrollTop = messages.scrollHeight;
    }
}
async function sync() {
    if (!session.state.settings || document.hidden) return;
    try {
        if (await session.sync()) { status('HTTPS aktarıcısı bağlı'); render(); }
    } catch (error) { status(error.message || String(error), true); }
}
async function update(action, busy = null) {
    if (busy) busy.disabled = true;
    try { await action(); }
    catch (error) { status(error.message || String(error), true); }
    finally { if (busy) busy.disabled = false; }
}
function share(content, kind) {
    return bridge('share', { name: `CloseCells-${kind}.closecells`, content });
}
function openFile(content) {
    if (!content) return;
    reviewing = session.inspectFile(content);
    const { kind, invite } = reviewing;
    const info = {
        settings: ['HTTPS ayarları', `Aktarıcı adresi\n${reviewing.origin}`, 'Ayarları kaydet'],
        invite: ['Davet', invite ? `${invite.name}\nCihaz kodu ${code(invite.id)}\nGönderenle bu kodu doğrula.` : '', 'Kabul et ve paylaş'],
        response: ['Davet kabulü', invite ? `${invite.name}\nCihaz kodu ${code(invite.id)}\nOnaylamadan önce kodu karşı tarafla doğrula.` : '', 'Onayla ve paylaş'],
        confirmation: ['Davet onayı', 'Bekleyen daveti onaylayıp kişiyi ekle.', 'Kişiyi ekle']
    }[kind];
    element('reviewTitle').textContent = info[0];
    element('reviewText').textContent = info[1];
    element('reviewAccept').textContent = info[2];
    element('review').hidden = false;
    element('reviewAccept').focus();
}

async function main() {
    session = await Session.open(bridge);
    const bind = (id, action) => element(id).addEventListener('click', event => { void update(action, event.currentTarget); });
    bind('settings', () => page('setup'));
    bind('closeSettings', () => page(current ? 'chat' : 'home'));
    bind('back', () => { current = ''; page('home'); });
    bind('invite', async () => {
        if (!session.state.profile) { page('setup'); status('Önce görünen adını kaydet.'); return; }
        await share(await session.invite(), 'Davet');
    });
    bind('open', async () => openFile(await bridge('pick')));
    bind('reviewCancel', () => element('review').hidden = true);
    bind('reviewAccept', async () => {
        const file = reviewing;
        element('review').hidden = true;
        if (file.kind === 'settings') {
            await session.saveSettings({ origin: file.origin, access: file.access });
            page('home');
            if (!session.state.profile) page('setup');
            void sync();
        } else if (file.kind === 'invite') await share(await session.accept(file), 'Kabul');
        else if (file.kind === 'response') {
            const receipt = await session.confirm(file);
            render();
            await share(receipt, 'Onay');
        } else { current = await session.pair(file); page('chat'); }
    });
    element('configure').addEventListener('submit', event => {
        event.preventDefault();
        void update(async () => {
            const config = readSettings(element('origin').value,
                element('access').value.trim() || session.state.settings?.access || '');
            await session.saveProfile(element('name').value);
            await session.saveSettings(config);
            page(current ? 'chat' : 'home');
            void sync();
        }, event.submitter);
    });
    element('send').addEventListener('submit', event => {
        event.preventDefault();
        void update(async () => {
            const input = element('text');
            if (!input.value.trim()) return;
            await session.send(current, input.value);
            input.value = '';
            render();
            void sync();
        }, event.submitter);
    });
    window.closeCellsOpenedFile = () => update(async () => openFile(await bridge('pendingFile')));
    page(session.state.settings && session.state.profile ? 'home' : 'setup');
    status(session.state.settings ? 'HTTPS aktarıcısına bağlanılıyor…' : 'Başlamak için HTTPS ayarlarını kaydet.');
    await window.closeCellsOpenedFile();
    void sync();
    window.setInterval(sync, 6000);
    document.addEventListener('visibilitychange', sync);
}
void main().catch(error => status(error.message || 'CloseCells başlatılamadı.', true));

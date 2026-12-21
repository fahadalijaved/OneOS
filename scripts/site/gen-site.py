#!/usr/bin/env python3
"""Rewrites the data-driven parts of the OneOS website (gh-pages index.html) from the app's model.

  scripts/site/dump-model.sh model.json          # real Kotlin model -> JSON (Gradle, ~3 min cold)
  scripts/site/gen-site.py --model model.json --page index.html --out index.new.html

Rewritten: the systems cards and their counts, the device list (dots, rings, forms), the form and kind filters,
the system filter / compare picks / hero list / footer list, the catalog numbers, the title and meta text, and the
JS constants that depend on them (CATALOG_TOTAL, EXTRA entries of new systems).
Untouched: CSS, the rest of the JS, artwork of existing cards, ratings and wording of existing systems, credits.
The input page may be the live one or one this script already wrote (re-running is idempotent).

A ring on a dot = ImageChoice.tested in Profiles.kt (--carry-tested also keeps rings the input page had). Status words the model has no field for ("Works on some
tries", "Does not start") are carried over from the input page for pairs the model does not mark tested.
A new image the script does not know stops it with a message: add it to IMAGE_SYSTEM (and NEW_SYSTEMS if it
needs a card).
"""
import argparse, base64, html, json, re, sys
from pathlib import Path

# ---- image id (Images.kt) -> site system id ---------------------------------------------------------------
# The app shows the Pad 4 tablet image as "ColorOS 17" with ColorOS artwork (SystemsActivity), HyperOS 4 Global
# on a card of its own, Evolution X / Android 18 / Pixel 18 / PixelOS on cards of their own.
IMAGE_SYSTEM = {
    'coloros17-findn6': 'coloros', 'coloros17-findx9u': 'coloros', 'coloros17-findx9u-in': 'coloros',
    'coloros17-findx9u-in-1105': 'coloros', 'oxygenos17-opd2514': 'coloros',
    'originos7-pd2609ma': 'originos',
    'nothingos5-metroid': 'nothing', 'nothingos5-asteroids': 'nothing',
    'pixel11fold-yogi': 'pixel', 'pixel11pro-kodiak': 'pixel', 'pixel9proxl-komodo': 'pixel',
    'pixel18-panther': 'pixel18', 'android18-gsi': 'android18',
    'evox17-garnet': 'evox', 'pixelos17-onyx': 'pixelos',
    'infinityx41-findx9u': 'infinityx', 'lineage24-infiniti': 'lineage',
    'hyperos-lhasa': 'hyperos', 'hyperos-hongkong': 'hyperos4',
    'oxygenos16-cph2745': 'oxygenos', 'oneui95-s948b': 'oneui',
    'helloui17-wukong': 'helloui',
}
# Card order (the "Featured" sort and the 3D ring). Cards not listed go last.
ORDER = ['coloros', 'originos', 'nothing', 'pixel', 'pixel18', 'android18', 'evox', 'pixelos', 'helloui', 'infinityx',
         'lineage', 'hyperos', 'hyperos4', 'oxygenos', 'oneui']
# Systems the live page did not have. art = os_*.webp in app/src/full/res/drawable-nodpi. Texts come from the
# Images.kt blurbs and comments and the release notes; ratings are editorial, so new systems carry none.
NEW_SYSTEMS = {
    'pixel18': dict(name='Pixel 18', short='Pixel 18', maker='Google', kind='Stock Android', color='#b5d33d', art='os_pixel18', py='50%',
        tag='Android 18 Developer Preview with the full Pixel experience.',
        base='Android 18 Developer Preview', status='Developer preview · expect rough edges',
        best=['A first look at Android 18', 'The full Pixel experience', 'Google apps'],
        feats=['Android 18 Developer Preview from the Pixel 7’s build', 'Google’s apps and Play services included', 'A preview: expect rough edges']),
    'android18': dict(name='Android 18', short='Android 18', maker='Google', kind='Stock Android', color='#3ddc84', art='os_android18', py='50%',
        tag='Google’s own Android 18 Developer Preview build.',
        base='Android 18 Developer Preview', status='Developer preview · expect rough edges',
        best=['A first look at Android 18', 'Google apps'],
        feats=['Google’s own Android 18 Developer Preview build, with Google’s apps', 'A plainer build than Pixel 18, which has the full Pixel experience', 'A preview: expect rough edges']),
    'evox': dict(name='Evolution X', short='Evolution X', maker='Evolution X project', kind='Custom ROM', color='#c9a227', art='os_evox', py='50%',
        tag='Pixel style with deep customization.',
        base='Android 17 custom ROM', status='Custom ROM · new, mostly untested',
        best=['Tweakers', 'Pixel style', 'Customization'],
        feats=['Pixel style with deep customization', 'Android 17, built for the Galaxy A series’ CPUs', 'Fingerprint place, optical touch and One UI 9.5 camera files shared with PixelOS']),
    'pixelos': dict(name='PixelOS', short='PixelOS', maker='PixelOS project', kind='Custom ROM', color='#4fb3d9', art='os_pixelos', py='50%',
        tag='The Pixel experience, built for Galaxy A-series chips.',
        base='Android 17 custom ROM', status='Custom ROM · new, mostly untested',
        best=['Pixel experience', 'Google apps', 'Newer S and A chips'],
        feats=['The Pixel experience with Google’s apps', 'Built for the Galaxy A series’ CPUs, so the newer S and A chips run it too', 'Fingerprint place and icon, lock screen, status bar, brightness range and Dolby are worked out per phone']),
    'hyperos4': dict(name='HyperOS 4', short='HyperOS 4', maker='Xiaomi', kind='OEM skin', color='#e4572e', art='os_hyperos_global', py='50%',
        tag='Xiaomi’s HyperOS 4 global build, with Google apps.',
        base='Android 17', status='Global build · tested on the Galaxy A36',
        best=['Ecosystem look', 'Google apps', 'Animations'],
        feats=['Xiaomi’s HyperOS 4 global build, with Google apps', 'On One UI 9.5 phones: home screen and Recents, Privacy Display on Samsung’s privacy panel, its own PIN, fingerprint and face', 'Gaze alert, call mic modes with a Quick Settings tile, VoIP sound output and wider back-gesture edges']),
    'helloui': dict(name='Hello UI 17', short='Hello UI', maker='Motorola', kind='OEM skin', color='#7b4fd6', art='os_helloui', py='50%',
        tag='Motorola’s Hello UI (Android 17) with Moto’s own apps and gestures.',
        base='Android 17', status='New · tested on the Galaxy A36',
        best=['Clean Moto style', 'Moto gestures', 'Google apps'],
        feats=['Motorola’s Hello UI from the signature 27 build (Android 17)', 'Moto’s own apps and gestures, with Google apps', 'Fingerprint, face unlock and Galaxy haptics worked out on the Galaxy A36']),
    'oxygenos': dict(name='OxygenOS 16', short='OxygenOS', maker='OnePlus', kind='OEM skin', color='#a23b72', art='os_oxygenos', py='50%',
        tag='OnePlus’s Android 16 system for phones on One UI 8.',
        base='Android 16', status='Experimental · for phones on One UI 8',
        best=['Phones held on One UI 8', 'Google apps'],
        feats=['OnePlus’s Android 16 system, for phones still on One UI 8.0 or 8.5', 'Google apps included', 'Experimental']),
}
# Profile labels that are internal names, not what people call the phone.
LABEL_OVERRIDE = {'f8u': 'Galaxy Z Fold8 Ultra'}
FORM_LABEL = {'BAR': 'Bar', 'FOLD': 'Fold', 'FLIP': 'Flip'}
NUM = ['zero', 'one', 'two', 'three', 'four', 'five', 'six', 'seven', 'eight', 'nine', 'ten', 'eleven', 'twelve',
       'thirteen', 'fourteen', 'fifteen', 'sixteen', 'seventeen', 'eighteen', 'nineteen', 'twenty']
TABLET_ICON = ('<svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M4.5 4h15A2.5 2.5 0 0 1 22 6.5v11a2.5 2.5 0 0 1-2.5 2.5h-15A2.5 2.5 0 0 1 2 17.5v-11A2.5 2.5 0 0 1 4.5 4Zm14.5 8a1 1 0 1 0-2 0 1 1 0 0 0 2 0Z"/></svg>')

def esc(s): return html.escape(s, quote=True)
def die(msg): sys.exit('gen-site: ' + msg)
def sub1(pat, repl, text, flags=0, what=''):
    new, n = re.subn(pat, lambda m: repl, text, count=1, flags=flags)
    if n != 1: die('page structure changed, did not find ' + (what or pat[:60]))
    return new
def jsq(s): return "'" + s.replace('\\', '\\\\').replace("'", "\\'") + "'"
def words(n): return NUM[n].capitalize()

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--model', required=True); ap.add_argument('--page', required=True); ap.add_argument('--out', required=True)
    ap.add_argument('--art-dir', default=str(Path(__file__).resolve().parents[2] / 'app-android/app/src/full/res/drawable-nodpi'))
    ap.add_argument('--carry-tested', action='store_true', help='also keep rings the input page had where the model says tested=false')
    ap.add_argument('--report', help='write a JSON change report here')
    a = ap.parse_args()
    model = json.load(open(a.model)); page = open(a.page, encoding='utf-8').read()
    profiles = [p for p in model['profiles'] if p['enabled']]

    # ---- parse the current page ----
    card_re = re.compile(r'<a class="sys shop-product-card" id="os-(\w+)".*?</a>', re.S)
    cards = {}
    for m in card_re.finditer(page):
        h = m.group(0); sid = m.group(1)
        g = lambda pat: re.search(pat, h, re.S).group(1)
        cards[sid] = dict(html=h, color=g(r'style="--c:(#\w+)"'), kind=g(r'sys__kind">([^<]*)<'), name=g(r'<h3>([^<]*)<span'))
    if not cards: die('no system cards found')
    short = {m.group(2): m.group(3) for m in re.finditer(r'<a href="#os-(\w+)" data-os="(\w+)" style="--c:#\w+">([^<]*)</a>', page.split('id="heroList"')[1].split('</div>')[0])}
    picks = {m.group(1): m.group(2) == 'true' for m in re.finditer(r'data-cmp="(\w+)" aria-pressed="(\w+)"', page)}
    colors = {sid: c['color'].lower() for sid, c in cards.items()}
    c2sys = {v: k for k, v in colors.items()}
    old = {}
    for m in re.finditer(r'<button class="list dev-row" type="button" data-dev="([\w-]+)">(.*?)</button>', page, re.S):
        for c, t in re.findall(r'style="--c:(#\w+)" title="([^"]*)"', m.group(2)):
            mm = re.match(r'(.*) \((.*)\)$', t)
            if c.lower() in c2sys and mm: old[(m.group(1), c2sys[c.lower()])] = mm.group(2).lower()
    if 'hyperos4' not in cards:  # first run after the split: the old HyperOS rings were HyperOS 4 Global (the only tested HyperOS image)
        for (d_, s_), v in list(old.items()):
            if s_ == 'hyperos' and v == 'tested': old[(d_, 'hyperos4')] = 'tested'; old[(d_, 'hyperos')] = 'untested'
    first_row = re.search(r'<button class="list dev-row" type="button" data-dev="[\w-]+"><div class="list-item-icon">(<svg.*?</svg>)</div>.*?<div class="list-item-chevron" aria-hidden="true">(<svg.*?</svg>)</div></button>', page, re.S)
    ICON, CHEV = first_row.group(1), first_row.group(2)

    # ---- systems in this run ----
    sysdef = {}
    for sid, c in cards.items():
        sysdef[sid] = dict(name=c['name'], kind=c['kind'], color=c['color'])
    for p in profiles:
        for ch in p['choices']:
            if ch['imageId'] not in IMAGE_SYSTEM: die("image %s (%s) has no site system: add it to IMAGE_SYSTEM" % (ch['imageId'], ch['system']))
    used = {IMAGE_SYSTEM[ch['imageId']] for p in profiles for ch in p['choices']}
    for sid in sorted(used):
        if sid not in sysdef:
            if sid not in NEW_SYSTEMS: die('system %s needs an entry in NEW_SYSTEMS' % sid)
            n = NEW_SYSTEMS[sid]; sysdef[sid] = dict(name=n['name'], kind=n['kind'], color=n['color'])
    clash = [c for c in {v['color'].lower() for v in sysdef.values()} if sum(1 for v in sysdef.values() if v['color'].lower() == c) > 1]
    if clash: die('two systems share a colour: %s' % clash)
    sids = [s for s in ORDER if s in sysdef] + [s for s in sysdef if s not in ORDER]
    for sid in list(sids):
        if sid not in used: print('warning: system %s is no longer offered by any phone; keeping its card with 0 models' % sid, file=sys.stderr)

    # ---- devices ----
    devs = []
    for p in profiles:
        form = 'Tablet' if 'tablet' in p['notes'] else FORM_LABEL[p['form']]
        by = {}
        for ch in p['choices']:
            sid = IMAGE_SYSTEM[ch['imageId']]
            e = by.setdefault(sid, dict(tested=False, tablet=False))
            e['tested'] |= ch['tested']; e['tablet'] |= (ch.get('variant') == 'tablet')
        builds = []
        for sid, e in by.items():
            if e['tested']: st = 'tested'
            else:
                st = old.get((p['id'], sid), 'untested')
                if st == 'tested' and not a.carry_tested: st = 'untested'  # a ring comes from tested=true only
            builds.append((sid, st, e['tablet']))
        devs.append(dict(id=p['id'], label=LABEL_OVERRIDE.get(p['id'], p['label']), model=p['modelPrefix'], code=p['codename'], soc=p['soc'], form=form, builds=builds))
    models = {s: sum(1 for d in devs if any(b[0] == s for b in d['builds'])) for s in sids}
    verified = {s: sum(1 for d in devs if any(b[0] == s and b[1] == 'tested' for b in d['builds'])) for s in sids}
    n_builds = sum(len(d['builds']) for d in devs); n_tested = sum(1 for d in devs for b in d['builds'] if b[1] == 'tested')
    N = len(devs)

    def dot(sid, st, tablet):
        nm = sysdef[sid]['name'] + (' · tablet build' if tablet else '')
        return '<span class="dot%s" style="--c:%s" title="%s (%s)"></span>' % (' dot--tested' if st == 'tested' else '', sysdef[sid]['color'], esc(nm), st)
    def row(d):
        icon = TABLET_ICON if d['form'] == 'Tablet' else ICON
        return ('<button class="list dev-row" type="button" data-dev="%s"><div class="list-item-icon">%s</div><div class="list-item-content"><div class="body-text row__name">%s</div>'
                '<div class="information-wrapper"><div class="information"><span class="row__model">%s</span><i>·</i><span class="row__code">%s</span><i>·</i><span class="row__chip">%s</span><i>·</i><span class="row__form">%s</span></div></div></div>'
                '<span class="row__dots">%s</span><div class="list-item-chevron" aria-hidden="true">%s</div></button>') % (
                d['id'], icon, esc(d['label']), esc(d['model']), esc(d['code']), esc(d['soc']), d['form'], ''.join(dot(*b) for b in d['builds']), CHEV)

    # ---- cards ----
    art = Path(a.art_dir)
    def card_html(sid):
        if sid in cards:
            h = cards[sid]['html']
            return re.sub(r'(sys__count"><span class="shop-product-pill shop-product-price"><b>)\d+(</b>&nbsp;models</span><span class="shop-product-pill"><b>)\d+(</b>)',
                          lambda m: '%s%d%s%d%s' % (m.group(1), models[sid], m.group(2), verified[sid], m.group(3)), h, count=1)
        n = NEW_SYSTEMS[sid]; f = art / (n['art'] + '.webp')
        if not f.is_file(): die('artwork missing: %s' % f)
        uri = 'data:image/webp;base64,' + base64.b64encode(f.read_bytes()).decode()
        return ('<a class="sys shop-product-card" id="os-{id}" href="#os-{id}" style="--c:{c}" data-id="{id}" aria-label="{n} — view details"><div class="shop-product-card-background sys__shot">'
                '<img style="--py:{py}" src="{uri}" alt="" loading="lazy" decoding="async" draggable="false"></div><div class="shop-product-card-gradient" aria-hidden="true"></div>'
                '<div class="shop-product-card-content"><div class="shop-product-card-meta"><span class="shop-product-pill sys__kind">{k}</span></div><h3>{n}<span class="sys__maker">{mk}</span></h3>'
                '<p class="sys__tag">{t}</p><div class="shop-product-card-meta sys__count"><span class="shop-product-pill shop-product-price"><b>{m}</b>&nbsp;models</span>'
                '<span class="shop-product-pill"><b>{v}</b>&nbsp;verified</span><span class="shop-product-pill">View →</span></div></div></a>').format(
                id=sid, c=n['color'], n=esc(n['name']), py=n['py'], uri=uri, k=esc(n['kind']), mk=esc(n['maker']), t=esc(n['tag']), m=models[sid], v=verified[sid])

    # ---- rewrite the page ----
    out = page
    first = min(m.start() for m in card_re.finditer(out)); last = max(m.end() for m in card_re.finditer(out))
    out = out[:first] + ''.join(card_html(s) for s in sids) + out[last:]
    rows_i = out.index('<div class="list-group dev-list" id="devGrid">') + len('<div class="list-group dev-list" id="devGrid">')
    rows_j = out.index('</div>\n<div class="empty is-off" id="devEmpty">')
    out = out[:rows_i] + ''.join(row(d) for d in devs) + out[rows_j:]

    shorts = {s: short.get(s) or (NEW_SYSTEMS[s]['short'] if s in NEW_SYSTEMS else sysdef[s]['name']) for s in sids}
    out = sub1(r'(<div class="hero-systems" id="heroList" aria-label="Systems in the catalog">).*?(</div>)',
               '<div class="hero-systems" id="heroList" aria-label="Systems in the catalog">' + ''.join(
                   '<a href="#os-%s" data-os="%s" style="--c:%s">%s</a>' % (s, s, sysdef[s]['color'], esc(shorts[s])) for s in sids) + '</div>', out, re.S, 'heroList')
    kinds = []
    for s in sids:
        if sysdef[s]['kind'] not in kinds: kinds.append(sysdef[s]['kind'])
    out = sub1(r'<div class="tabs" id="kindChips".*?</div>', '<div class="tabs" id="kindChips" role="group" aria-label="Filter by type"><button class="tab" type="button" data-kind="All" aria-pressed="true">All<small>%d</small></button>%s</div>' % (
        len(sids), ''.join('<button class="tab" type="button" data-kind="%s" aria-pressed="false">%s<small>%d</small></button>' % (esc(k), esc(k), sum(1 for s in sids if sysdef[s]['kind'] == k)) for k in kinds)), out, re.S, 'kindChips')
    out = sub1(r'(<select class="select" id="devOS">).*?(</select>)', '<select class="select" id="devOS"><option value="all">All systems</option>%s</select>' % ''.join(
        '<option value="%s">%s</option>' % (s, esc(sysdef[s]['name'])) for s in sids), out, re.S, 'devOS')
    forms = [f for f in ['Bar', 'Fold', 'Flip', 'Tablet'] if any(d['form'] == f for d in devs)]
    out = sub1(r'<div class="tabs" id="formChips".*?</div>', '<div class="tabs" id="formChips" role="group" aria-label="Filter by form factor"><button class="tab" type="button" data-form="all" aria-pressed="true">All forms<small>%d</small></button>%s</div>' % (
        N, ''.join('<button class="tab" type="button" data-form="%s" aria-pressed="false">%s<small>%d</small></button>' % (f.lower(), f, sum(1 for d in devs if d['form'] == f)) for f in forms)), out, re.S, 'formChips')
    out = sub1(r'(<div class="count" id="devCount" aria-live="polite">).*?(</div>)', '<div class="count" id="devCount" aria-live="polite">Showing <b>%d</b> of <b>%d</b> models</div>' % (N, N), out, re.S, 'devCount')
    for i, v in (('statOS', len(sids)), ('statDev', N), ('statBuilds', n_builds), ('statTested', n_tested)):
        out = re.sub(r'(id="%s">)\d+(</b>)' % i, lambda m, v=v: '%s%d%s' % (m.group(1), v, m.group(2)), out, count=1)
    out = sub1(r'(id="comparePick" role="group" aria-label="Choose systems to compare">).*?(</div>)', 'id="comparePick" role="group" aria-label="Choose systems to compare">' + ''.join(
        '<button class="pick" style="--c:%s" type="button" data-cmp="%s" aria-pressed="%s">%s</button>' % (sysdef[s]['color'], s, 'true' if picks.get(s) else 'false', esc(shorts[s])) for s in sids) + '</div>', out, re.S, 'comparePick')
    out = sub1(r'(id="footerOS">).*?(</ul>)', 'id="footerOS">' + ''.join('<li><a href="#os-%s" data-os="%s">%s</a></li>' % (s, s, esc(sysdef[s]['name'])) for s in sids) + '</ul>', out, re.S, 'footerOS')

    # prerendered compare table: only the two number rows depend on the data (the script redraws all of it)
    sel = [s for s in sids if picks.get(s)]
    out = re.sub(r'(<tr><th scope="row">Supported</th>)(.*?)(</tr>)', lambda m: m.group(1) + ''.join('<td><b>%d</b> of %d models</td>' % (models[s], N) for s in sel) + m.group(3), out, count=1, flags=re.S)
    out = re.sub(r'(<tr><th scope="row">Verified</th>)(.*?)(</tr>)', lambda m: m.group(1) + ''.join('<td><b>%d</b> models</td>' % verified[s] for s in sel) + m.group(3), out, count=1, flags=re.S)

    # title, meta, hero subtitle, faq/legal wording
    names = [sysdef[s]['name'] for s in sids]
    out = sub1(r'(<meta name="description" content=")[^"]*(">)', '<meta name="description" content="OneOS is a catalog of %s operating systems for Samsung Galaxy phones and tablets: %s. Browse supported models and compare.">' % (NUM[len(sids)], esc(', '.join(names[:-1]) + ' and ' + names[-1])), out, what='meta description')
    out = sub1(r'<title>[^<]*</title>', '<title>OneOS — %s operating systems, one phone</title>' % words(len(sids)), out, what='title')
    out = sub1(r'(<span class="hero-subtitle">)[^<]*(</span>)', '<span class="hero-subtitle">%s systems, one phone.</span>' % words(len(sids)), out, what='hero subtitle')
    def rep(old_, new_):
        nonlocal out
        if new_ in out: return
        if old_ not in out: print('warning: wording not found (left as is): ' + old_[:50], file=sys.stderr); return
        out = out.replace(old_, new_, 1)
    rep('such as ColorOS, OriginOS, HyperOS, Nothing OS and One UI are made', 'such as ColorOS, OriginOS, HyperOS, OxygenOS, Nothing OS and One UI are made')
    rep('<b>Stock Android</b> is the clean reference experience, as seen on Pixel phones.', '<b>Stock Android</b> is the clean reference experience, as seen on Pixel phones, including Google’s Android 18 and Pixel 18 developer previews.')
    rep('<b>Custom ROMs</b> like LineageOS and Infinity-X are', '<b>Custom ROMs</b> like LineageOS, Infinity-X, PixelOS and Evolution X are')
    rep('the LineageOS project or Project Infinity X.', 'the LineageOS project, Project Infinity X, the PixelOS project or the Evolution X project.')

    # CSS: tablet glyph in the device dialog
    rep('.devglyph.flip{aspect-ratio:1/1.15;width:46%}', '.devglyph.flip{aspect-ratio:1/1.15;width:46%}\n.devglyph.tablet{aspect-ratio:1.45/1;width:62%}')
    # JS: totals, EXTRA of new systems, "not rated" for systems without ratings
    out = sub1(r'const CATALOG_TOTAL = \d+;', 'const CATALOG_TOTAL = %d;' % N, out, what='CATALOG_TOTAL')
    ex_i = out.index('const EXTRA = {'); ex_j = out.index('\n};\n', ex_i)
    block = out[ex_i:ex_j]; add = ''
    for s in sids:
        if re.search(r'^  %s: \{' % s, block, re.M) or s not in NEW_SYSTEMS: continue
        n = NEW_SYSTEMS[s]
        add += ",\n  %s: {\n    base: %s, status: %s,\n    best: [%s],\n    feats: [%s]\n  }" % (s, jsq(n['base']), jsq(n['status']), ', '.join(map(jsq, n['best'])), ', '.join(map(jsq, n['feats'])))
    out = out[:ex_j] + add + out[ex_j:]
    for s in sids:
        if s not in NEW_SYSTEMS and not re.search(r'^  %s: \{' % s, block, re.M): print('warning: no EXTRA entry for %s' % s, file=sys.stderr)
    rep('<div class="rate">${RATE_LABELS.map(', '<div class="rate">${!x.rate ? \'<p class="stack-text">Not rated yet.</p>\' : RATE_LABELS.map(')
    rep("row(l, (o, x) => `${segs(x.rate[i])}<span>${x.rate[i]}/5</span>`)", "row(l, (o, x) => x.rate ? `${segs(x.rate[i])}<span>${x.rate[i]}/5</span>` : '—')")

    Path(a.out).write_text(out, encoding='utf-8')

    # ---- report ----
    new_ids = {d['id'] for d in devs}; old_ids = set(re.findall(r'data-dev="([\w-]+)"', page))
    lost = sorted('%s/%s' % k for k, v in old.items() if v == 'tested' and any(d['id'] == k[0] and any(b[0] == k[1] for b in d['builds']) and not any(b[0] == k[1] and b[1] == 'tested' for b in d['builds']) for d in devs))
    rep_ = dict(systems=sids, added_systems=[s for s in sids if s not in cards], models_before=len(old_ids), models_after=N,
                added_models=sorted(new_ids - old_ids), removed_models=sorted(old_ids - new_ids), builds=n_builds, tested=n_tested,
                per_system={s: [models[s], verified[s]] for s in sids}, forms={f: sum(1 for d in devs if d['form'] == f) for f in forms},
                old_tested_now_untested=lost, size=len(out))
    if a.report: Path(a.report).write_text(json.dumps(rep_, indent=1))
    print(json.dumps(rep_, indent=1))

main()

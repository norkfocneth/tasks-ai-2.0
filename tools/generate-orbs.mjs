// Node 24+. Pass a checkout of Jakubantalik/thinking-orbs at
// de85557ca220332586d070d8788c0e1d6e877a0d. Android builds use the checked-in frames.
import { registerHooks } from 'node:module';
import { resolve, dirname } from 'node:path';
import { pathToFileURL, fileURLToPath } from 'node:url';
import { writeFileSync, mkdirSync } from 'node:fs';
const source = pathToFileURL(resolve(process.argv[2], 'src/engine/index.ts')).href;
registerHooks({resolve(s, ctx, next) {
  return next(s.startsWith('.') && !s.endsWith('.ts') ? s + '.ts' : s, ctx);
}});
const {resolvePreset, MODE_FRAMES, STATE_TO_MODE} = await import(source);
const main = resolve(dirname(fileURLToPath(import.meta.url)), '../app/src/main');
const output = main + '/assets/orbs';
mkdirSync(output, {recursive:true});
const coord = v => Math.round(v * 128);
const opacity = mark => Math.round(255 * Math.max(0, Math.min(1, (mark.a ?? 1) * (1-mark.white))));
for (const state of Object.keys(STATE_TO_MODE)) {
  for (const size of [20,64]) {
    const {mode,speed,opts} = resolvePreset(state,size);
    const frames = [];
    for (let i=0; i<132; i++) {
      const {dots,lines} = MODE_FRAMES[mode](size,(0.6+i/30)*speed,opts);
      const frame = Buffer.alloc(4 + 7*dots.length + 11*lines.length);
      let pos = frame.writeUInt16LE(lines.length);
      pos = frame.writeUInt16LE(dots.length,pos);
      for (const line of lines) {
        for(const k of ['x1','y1','x2','y2','w']) pos=frame.writeInt16LE(coord(line[k]),pos);
        pos=frame.writeUInt8(opacity(line),pos);
      }
      for (const dot of dots) {
        for(const k of ['x','y','r']) pos=frame.writeInt16LE(coord(dot[k]),pos);
        pos=frame.writeUInt8(opacity(dot),pos);
      }
      frames.push(frame);
    }
    writeFileSync(output+'/'+state+'_'+size+'.orb',Buffer.concat(frames));
  }
}
// Searching's dotted globe remains recognizable when masked by the Android launcher.
const preset=resolvePreset('searching',64);
const icon=MODE_FRAMES[preset.mode](64,1.7,preset.opts).dots;
const path = icon.map(d=>{
  const x=d.x.toFixed(2), y=d.y.toFixed(2), r=Math.max(.48,d.r).toFixed(2);
  const fill=d.x<32?'#097784':'#AE437D';
  return '    <path android:fillColor="'+fill+'" android:fillAlpha="'+Math.max(.28,opacity(d)/255).toFixed(3)+'" android:pathData="M'+x+','+y+' m-'+r+',0 a'+r+','+r+' 0,1 0,'+(2*r).toFixed(2)+',0 a'+r+','+r+' 0,1 0,-'+(2*r).toFixed(2)+',0Z"/>';
}).join('\n');
writeFileSync(main+'/res/drawable/orb_launcher.xml','<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" android:height="108dp" android:viewportWidth="96" android:viewportHeight="96">\n<group android:translateX="16" android:translateY="16">\n'+path+'\n</group>\n</vector>\n');
const small = resolvePreset('searching',20);
const notification = MODE_FRAMES[small.mode](20,1.7,small.opts).dots
  .filter(d=>opacity(d) >= 56).map(d=>{
    const r=Math.max(.5,d.r).toFixed(2), dia=(2*r).toFixed(2);
    return '<path android:fillColor="#FFFFFFFF" android:pathData="M'+d.x.toFixed(2)+','+d.y.toFixed(2)+' m-'+r+',0 a'+r+','+r+' 0,1 0,'+dia+',0 a'+r+','+r+' 0,1 0,-'+dia+',0Z"/>';
  }).join('\n');
writeFileSync(main+'/res/drawable/orb_notification.xml','<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp" android:viewportWidth="20" android:viewportHeight="20">\n'+notification+'\n</vector>\n');

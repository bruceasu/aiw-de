(() => {
  'use strict';
  const formats = ['image/png', 'image/jpeg', 'image/gif', 'image/webp'];
  const limit = 512 * 1024;
  const t = key => window.aiwI18n?.t(key) || key;
  const message = 'Choose up to four PNG, JPEG, GIF or WebP images, totaling 512 KiB.';
  function mime(file) {
    if (formats.includes(file.type)) return file.type;
    if (file.type && file.type !== 'application/octet-stream') return '';
    const ext = file.name?.split('.').pop().toLowerCase();
    return {png:'image/png', jpg:'image/jpeg', jpeg:'image/jpeg', gif:'image/gif', webp:'image/webp'}[ext] || '';
  }

  function thumbnail(src, name) {
    const img = document.createElement('img');
    img.alt = name;
    img.src = src;
    img.width = 96;
    img.height = 72;
    img.style.objectFit = 'contain';
    return img;
  }

  window.aiwImageList = images => {
    const list = document.createElement('div');
    list.className = 'form-actions';
    for (const image of images || []) {
      if (!formats.includes(image.mime) || typeof image.base64 !== 'string') continue;
      const src = 'data:' + image.mime + ';base64,' + image.base64;
      const link = document.createElement('a');
      link.href = src;
      link.download = image.sha256 + '.' + image.mime.split('/')[1];
      link.append(thumbnail(src, t('Attached image')));
      list.append(link);
    }
    return list;
  };

  window.aiwImageInput = (textarea, options = {}) => {
    const picker = document.createElement('input');
    picker.type = 'file';
    picker.multiple = true;
    picker.accept = formats.join(',');
    const label = document.createElement('label');
    label.className = 'field';
    label.append(t(options.label || 'Paste or choose images'), picker);
    const list = document.createElement('div'), notice = document.createElement('small');
    list.className = 'form-actions';
    notice.setAttribute('role', 'status');
    const container = document.createElement('div');
    container.append(label, list, notice);
    (options.after || textarea.closest('label') || textarea).after(container);
    let entries = [];
    function changed() {
      list.replaceChildren();
      for (const entry of entries) {
        const remove = document.createElement('button');
        remove.type = 'button';
        remove.className = 'btn ghost';
        remove.setAttribute('aria-label', t('Remove image') + ' · ' + entry.name);
        remove.append(thumbnail(entry.url, entry.name), ' ×');
        remove.onclick = () => {
          if (textarea.disabled || textarea.readOnly) return;
          entries = entries.filter(item => item !== entry);
          if (entry.file) URL.revokeObjectURL(entry.url);
          notice.textContent = '';
          changed();
        };
        list.append(remove);
      }
      options.onChange?.();
      textarea.dispatchEvent(new CustomEvent('aiw:image-change', {bubbles:true}));
    }
    function add(files) {
      if (textarea.disabled || textarea.readOnly || !files.length) return;
      const bytes = entries.reduce((n, e) => n + e.size, 0) + files.reduce((n, f) => n + f.size, 0);
      if (entries.length + files.length > 4 || bytes > limit || files.some(f => !f.size || !mime(f))) {
        notice.textContent = t(message);
        return;
      }
      notice.textContent = '';
      entries.push(...files.map(file => ({file, size:file.size, name:file.name || t('Attached image'), url:URL.createObjectURL(file)})));
      changed();
    }
    picker.onchange = () => { add([...picker.files]); picker.value = ''; };
    const bindPaste = field => field.addEventListener('paste', event => {
      if(field.disabled || field.readOnly)return;
      const clipboard = event.clipboardData;
      const clipboardFiles = [...(clipboard?.files || [])];
      if (!clipboardFiles.length) {
        for (const item of clipboard?.items || []) if (item.kind === 'file') {
          const file = item.getAsFile(); if (file) clipboardFiles.push(file);
        }
      }
      const files = clipboardFiles.filter(file => file.type.startsWith('image/') || mime(file));
      if (!files.length) return;
      event.preventDefault();
      add(files);
      const plain = clipboard.getData('text/plain');
      if (plain && typeof field.setRangeText === 'function') {
        const start=field.selectionStart,end=field.selectionEnd;
        const room=field.maxLength<0?plain.length:Math.max(0,field.maxLength-field.value.length+end-start);
        field.setRangeText(plain.slice(0,room),start,end,'end');
        field.dispatchEvent(new Event('input',{bubbles:true}));
      }
    });
    bindPaste(textarea);
    async function encode(entry) {
      if (entry.image) return entry.image;
      const bytes = await entry.file.arrayBuffer();
      const hash = await crypto.subtle.digest('SHA-256', bytes);
      const sha256 = [...new Uint8Array(hash)].map(n => n.toString(16).padStart(2, '0')).join('');
      const base64 = await new Promise((resolve, reject) => {
        const reader = new FileReader();
        reader.onload = () => resolve(reader.result.split(',')[1]);
        reader.onerror = () => reject(reader.error);
        reader.readAsDataURL(entry.file);
      });
      entry.image = {id:sha256, mime:mime(entry.file), sha256, base64};
      return entry.image;
    }
    function restore(images = []) {
      for (const entry of entries) if (entry.file) URL.revokeObjectURL(entry.url);
      entries = images.map(image => ({image, name:t('Attached image'), size:Math.floor(image.base64.length*3/4)
        - (image.base64.endsWith('==') ? 2 : image.base64.endsWith('=') ? 1 : 0), url:'data:'+image.mime+';base64,'+image.base64}));
      notice.textContent = '';
      changed();
    }
    async function images() {
      const selected = await Promise.all(entries.map(encode));
      return [...new Map(selected.map(image => [image.sha256, image])).values()];
    }
    return {images, clear:() => restore(), has:() => entries.length > 0, restore, bindPaste};
  };
})();

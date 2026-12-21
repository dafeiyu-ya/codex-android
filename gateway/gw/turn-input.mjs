// Input checks run before the draft is accepted into the queue. Never turn failures into path-only requests.
export function attachmentKind(file){
  if(/\.(?:png|jpe?g|webp|gif)$/i.test(file))return 'image';
  if(/\.pdf$/i.test(file))return 'pdf';
  if(/\.(?:wav|mp3|m4a|ogg|webm)$/i.test(file))return 'audio';
  if(/\.(?:mp4|mov|avi|mkv|m4v|3gp|flv|wmv|flac|aac|opus|wma|amr|zip|rar|7z|gz|tar|apk|jar|docx?|xlsx?|pptx?|heic|heif|avif|bmp|tiff?)$/i.test(file))return 'unsupported';
  return 'text';
}
export function checkedAttachments(paths, resolve) {
  if (paths === undefined) return {files: []};
  if (!Array.isArray(paths) || paths.length > 8) return {error:'最多选择 8 个附件'};
  let bytes = 0;
  const files = [];
  for (const path of paths) {
    if (typeof path !== 'string' || !path || path.length > 1200) return {error:'附件路径无效'};
    const item = resolve(path);
    if (item.error || item.file !== path || !Number.isSafeInteger(item.size) || item.size < 0)
      return {error:'附件必须是工作区内可访问的普通文件'};
    if (item.size > 8*1024*1024) return {error:'单个附件不能超过 8 MiB'};
    if(attachmentKind(path)==='unsupported')return {error:'该格式不能直接作为模型输入，可在文件管理器中打开'};
    if(attachmentKind(path)==='text' && item.size > 256*1024)
      return {error:'单个 UTF-8 文本附件不能超过 256 KiB'};
    bytes += item.size;
    if (bytes > 12*1024*1024) return {error:'本轮附件总大小不能超过 12 MiB'};
    files.push(item.file);
  }
  return {files};
}

// Only match placeholders in the source, never in inserted argument text.
export function substituteArguments(source, args) {
  let matched = false;
  const fields = args ? args.split(/\s+/) : [];
  const text = source.replace(/\$(ARGUMENTS|[1-9])\b/g, (_, key) => {
    matched = true;
    return key === 'ARGUMENTS' ? args : (fields[Number(key)-1] ?? '');
  });
  return {text,matched};
}

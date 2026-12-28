// The imports of kite_async_bridge.c (#183). The host passes its side as the `kiteAsync` member of
// the object it creates the module with: read, seek, open, openRange, close and sleep answer with a Promise,
// tags and location answer at once. outOfMemory hears that a call was refused because it could not wait.
//
// With Asyncify an import must park the C stack itself. With JSPI the engine parks it on the Promise.
#if ASYNCIFY == 1
// Emscripten saves the stack of each waiting call in a block that it takes from malloc, and does not look whether
// it got one. Without it the call answers 0 with nothing done, and the stack lands at address 0. So the block of the
// first waiting call stays with this function: nothing can take it between two calls, and a module that
// cannot get the first one answers the byte source error of the bridge.
var kiteParked = (start) => {
  const parking = Asyncify.state === Asyncify.State.Normal;
  if (parking && !kiteParkBlock && !(kiteParkBlock = _malloc({{{ 12 + ASYNCIFY_STACK_SIZE }}}))) {
    Module['kiteAsync'].outOfMemory?.();
    return -2;
  }
  const answer = Asyncify.handleAsync(() => {
    // Emscripten takes its block right after this returns, before any other code runs.
    try { return start(); } finally { _free(kiteParkBlock); kiteParkBlock = 0; }
  });
  // The stack is back, and Emscripten has just freed the block.
  if (!parking) kiteParkBlock = _malloc({{{ 12 + ASYNCIFY_STACK_SIZE }}});
  return answer;
};
#else
var kiteParked = (start) => start();
#endif

addToLibrary({
  $kiteParked: kiteParked,
#if ASYNCIFY == 1
  $kiteParkBlock: 0,
  $kiteParked__deps: ['$Asyncify', '$ccall', '$kiteParkBlock', 'malloc', 'free'],
  // One way to call an export that can park, whichever mechanism the module was linked with.
  $kiteParked__postset: `
    Module['kiteAsyncStrategy'] = 'asyncify';
    Module['kiteAsyncCall'] = (name, args) => ccall(name, 'number', args.map(() => 'number'), args, { async: true });`,
#else
  $kiteParked__postset: `
    Module['kiteAsyncStrategy'] = 'jspi';
    Module['kiteAsyncCall'] = (name, args) => Promise.resolve(Module['_' + name](...args));`,
#endif

  kite_async_read__async: true,
  kite_async_read__deps: ['$kiteParked'],
  kite_async_read: (source, buf, len) => kiteParked(() => Module['kiteAsync'].read(source, buf, len)),

  kite_async_seek__async: true,
  kite_async_seek__deps: ['$kiteParked'],
  kite_async_seek: (source, offset, whence, result) => kiteParked(() => Module['kiteAsync'].seek(source, offset, whence, result)),

  kite_async_open__async: true,
  kite_async_open__deps: ['$kiteParked'],
  kite_async_open: (url, source, size, seekable) => kiteParked(() => Module['kiteAsync'].open(url, source, size, seekable)),

  kite_async_open_range__async: true,
  kite_async_open_range__deps: ['$kiteParked'],
  kite_async_open_range: (url, range, source, size, seekable) =>
    kiteParked(() => Module['kiteAsync'].openRange(url, range, source, size, seekable)),

  kite_async_close__async: true,
  kite_async_close__deps: ['$kiteParked'],
  kite_async_close: (source) => kiteParked(() => Module['kiteAsync'].close(source)),

  kite_async_sleep__async: true,
  kite_async_sleep__deps: ['$kiteParked'],
  kite_async_sleep: (usec) => kiteParked(() => Module['kiteAsync'].sleep(usec)),

  kite_async_tags: (source, tags) => Module['kiteAsync'].tags(source, tags),
  kite_async_location: (source, buf, cap) => Module['kiteAsync'].location(source, buf, cap),
});

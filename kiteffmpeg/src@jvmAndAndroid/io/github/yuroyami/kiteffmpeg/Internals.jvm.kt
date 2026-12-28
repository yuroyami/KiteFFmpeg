package io.github.yuroyami.kiteffmpeg

/** Dynamically registered JNI bridge. Every external below has exactly one four-field row in
 * native/kitecodec-jni/methods.def. Public actuals use the checked wrappers at the end of this file;
 * tokens and JNI exceptions never leave the module. */
internal object Internals {
    private external fun nativeAbiVersion(): Int
    private external fun nativeInit(): Int
    private external fun nativeAttachCurrentVm(): Int
    private external fun nativeIdentityReport(): String
    private external fun nativeConfiguration(): String
    private external fun nativeHasDecoder(name: String): Boolean
    private external fun nativeHasEncoder(name: String): Boolean
    private external fun nativeHasFilter(name: String): Boolean
    private external fun nativeErrorEagain(): Int
    private external fun nativeErrorEof(): Int
    private external fun nativeStrerror(code: Int): String
    private external fun nativeMediaTypeVideo(): Int
    private external fun nativeMediaTypeAudio(): Int
    private external fun nativeMediaTypeSubtitle(): Int
    private external fun nativeMediaTypeData(): Int
    private external fun nativeMediaTypeAttachment(): Int
    private external fun nativeLiveHandles(): Long
    private external fun nativeSetLogLevel(level: Int)
    private external fun nativeLogCaptureBegin(): Int
    private external fun nativeLogCaptureEnd(): Array<String?>?
    private external fun nativeRescaleQ(value: Long, sn: Int, sd: Int, dn: Int, dd: Int): Long
    private external fun nativePixelFormatName(value: Int): String?
    private external fun nativePixelFormatValue(name: String): Int
    private external fun nativeSampleFormatName(value: Int): String?
    private external fun nativeSampleFormatValue(name: String): Int
    private external fun nativeSeekFlagBackward(): Int
    private external fun nativeSeekFlagAny(): Int

    private external fun nativePacketAlloc(): Long
    private external fun nativePacketFree(token: Long)
    private external fun nativePacketClone(token: Long): Long
    private external fun nativePacketPts(token: Long): Long
    private external fun nativePacketDts(token: Long): Long
    private external fun nativePacketDuration(token: Long): Long
    private external fun nativePacketStreamIndex(token: Long): Int
    private external fun nativePacketSize(token: Long): Int
    private external fun nativePacketIsKeyframe(token: Long): Boolean
    private external fun nativePacketIsDiscard(token: Long): Boolean
    private external fun nativePacketIsDamaged(token: Long): Boolean
    private external fun nativePacketSkipStart(token: Long): Long
    private external fun nativePacketSceneParameter(token: Long, kind: Int): ByteArray?
    private external fun nativePacketSetSkipStart(token: Long, samples: Int): Int
    private external fun nativePacketPosition(token: Long): Long
    private external fun nativePacketCaptureTime(token: Long): Long
    private external fun nativePacketUnref(token: Long)
    private external fun nativePacketSetStreamIndex(token: Long, value: Int)
    private external fun nativePacketSetPts(token: Long, value: Long)
    private external fun nativePacketSetDts(token: Long, value: Long)
    private external fun nativePacketSetKeyframe(token: Long, keyframe: Boolean)
    private external fun nativePacketSetDuration(token: Long, value: Long)
    private external fun nativePacketRescale(token: Long, sn: Int, sd: Int, dn: Int, dd: Int)
    private external fun nativePacketMoveRef(destination: Long, source: Long)
    private external fun nativePacketBytes(token: Long): ByteArray
    private external fun nativePacketSideData(token: Long, type: Int): ByteArray?
    private external fun nativePacketCopyDirect(token: Long, destination: java.nio.ByteBuffer, position: Int): Int
    private external fun nativePacketCopyInto(token: Long, destination: ByteArray, destinationOffset: Int, offset: Int, length: Int): Int

    private external fun nativeFmtOpenInput2(
        path: String,
        keys: Array<String>?,
        values: Array<String>?,
        unusedKeysOut: Array<String?>?,
        interruptToken: Long,
    ): Long
    private external fun nativeFmtOpenInputIo(
        io: JniByteIo,
        seekable: Boolean,
        size: Long,
        url: String?,
        location: String?,
        mimeType: String?,
        opener: JniByteOpener?,
        keys: Array<String>?,
        values: Array<String>?,
        unusedKeysOut: Array<String?>?,
        interruptToken: Long,
    ): Long
    private external fun nativeFmtNestedIoAvailable(): Boolean
    private external fun nativeFmtAllocOutputIo(cb: JniByteSink, format: String, seekable: Boolean): Long
    private external fun nativeFmtFreeOutputIo(token: Long): Int
    private external fun nativeFmtAllocOutputFiles(format: String, path: String, sink: JniFileSink?): Long
    private external fun nativeFmtOutputFilesError(token: Long): Int
    private external fun nativeFmtFreeOutputFiles(token: Long): Int
    private external fun nativeInterruptNew(): Long
    private external fun nativeInterruptRaise(token: Long)
    private external fun nativeInterruptFree(token: Long)
    private external fun nativeSwrCreate(
        inRate: Int,
        inChannels: Int,
        inFormat: Int,
        outRate: Int,
        outChannels: Int,
        outFormat: Int,
        inLayout: String?,
        outLayout: String?,
    ): Long
    private external fun nativeSwrConvertFrame(swrToken: Long, outToken: Long, inToken: Long): Int
    private external fun nativeSwrFree(token: Long)
    private external fun nativeSwrDefaultLayoutMask(channels: Int): Long
    private external fun nativeLayoutMaskOf(layout: String): Long
    private external fun nativeLayoutMix(from: Long, to: Long): ByteArray
    private external fun nativeComponentNames(kind: Int): String
    private external fun nativeComponentOptions(kind: Int, name: String): String?
    private external fun nativeStreamCopyIdentity(dstToken: Long, srcToken: Long): Int
    private external fun nativeStreamSetMetadata(token: Long, key: String, value: String): Int
    private external fun nativeStreamSetDisposition(token: Long, bits: Int): Int
    private external fun nativeStreamSetFieldOrder(token: Long, frameToken: Long): Int
    private external fun nativeStreamSetSar(token: Long, num: Int, den: Int): Int
    private external fun nativeStreamSetAvgFrameRate(token: Long, num: Int, den: Int): Int
    private external fun nativeFmtAddChapter(
        fmtToken: Long,
        id: Long,
        startMicros: Long,
        endMicros: Long,
        keys: Array<String>?,
        values: Array<String>?,
    ): Int
    private external fun nativeFmtCloseInputIo(token: Long)
    private external fun nativeFmtChapterCount(token: Long): Int
    private external fun nativeFmtChapterGet(token: Long, index: Int, outFields: LongArray): Int
    private external fun nativeFmtChapterMetadata(token: Long, index: Int): Long
    private external fun nativeFmtProgramCount(token: Long): Int
    private external fun nativeFmtProgramGet(token: Long, index: Int, outFields: IntArray): Int
    private external fun nativeFmtProgramStream(token: Long, index: Int, position: Int): Int
    private external fun nativeFmtProgramMetadata(token: Long, index: Int): Long
    private external fun nativeFmtExportedBytes(token: Long, name: String): ByteArray?
    private external fun nativeFmtStreamGroups(token: Long): ByteArray?
    private external fun nativeFmtCloseInput(token: Long)
    private external fun nativeFmtInterrupt(token: Long)
    private external fun nativeFmtCut(token: Long): Int
    private external fun nativeFmtReadState(token: Long): Int
    private external fun nativeFmtFindStreamInfo(token: Long, maxPixels: Int): Int
    private external fun nativeFmtNbStreams(token: Long): Int
    private external fun nativeFmtStream(token: Long, index: Int): Long
    private external fun nativeFmtDurationMicros(token: Long): Long
    private external fun nativeFmtReadProgress(token: Long): Long
    private external fun nativeFmtDurationOrigin(token: Long): Int
    private external fun nativeFmtReadFrame(token: Long, packet: Long): Int
    private external fun nativeFmtSeekMicros(token: Long, stream: Int, micros: Long): Int
    private external fun nativeFmtReadPause(token: Long): Int
    private external fun nativeFmtReadPlay(token: Long): Int
    private external fun nativeFmtTakeTagChanges(token: Long, streamIndex: Int): Int
    private external fun nativeFmtLayoutStamp(token: Long): Long
    private external fun nativeFmtSetOpt(token: Long, key: String, value: String?): Int
    private external fun nativeFmtStartTime(token: Long): Long
    private external fun nativeFmtInputName(token: Long): String?
    private external fun nativeFmtIsSeekable(token: Long): Boolean
    private external fun nativeFmtCanSeekToByte(token: Long): Boolean
    private external fun nativeFmtIndexCount(token: Long, stream: Int): Int
    private external fun nativeFmtSize(token: Long): Long
    private external fun nativeFmtProtectionInfo(token: Long, stream: Int): ByteArray?
    private external fun nativeFmtNextKeyframe(token: Long, stream: Int, from: Int, outFields: LongArray): Int
    private external fun nativeFmtReadAt(token: Long, position: Long, size: Int): ByteArray
    private external fun nativeFmtSeekFile(token: Long, stream: Int, min: Long, target: Long, max: Long, flags: Int): Int
    private external fun nativeFmtMetadata(token: Long): Long
    private external fun nativeFmtAllocOutput(path: String?, format: String?): Long
    private external fun nativeFmtFreeOutput(token: Long): Int
    private external fun nativeFmtNewStream(format: Long, codec: Long): Long
    private external fun nativeFmtAvoidNegativeTs(token: Long)
    private external fun nativeFmtMuxerName(token: Long): String?
    private external fun nativeFmtIsNofile(token: Long): Int
    private external fun nativeFmtSetOutputInterrupt(token: Long, cell: Long)
    private external fun nativeStreamIsChapterText(token: Long): Int
    private external fun nativeMuxerHolds(format: String, codec: String): Int
    private external fun nativeFmtWriteHeader(token: Long): Int
    private external fun nativeFmtWriteFrame(token: Long, packet: Long): Int
    private external fun nativeFmtWriteTrailer(token: Long): Int
    private external fun nativeFmtGlobalHeader(token: Long): Boolean
    @JvmStatic private external fun nativeFmtDtsStep(token: Long): Int
    @JvmStatic private external fun nativeFmtClockRestarts(token: Long): Boolean
    @JvmStatic private external fun nativeFmtGeneratePts(token: Long)
    private external fun nativeCodecParSetExtradata(token: Long, bytes: ByteArray): Int
    @JvmStatic private external fun nativeCodecParSetInitialPadding(token: Long, samples: Int): Int
    private external fun nativeStreamSetCover(token: Long, codec: String, width: Int, height: Int): Int
    private external fun nativeStreamSetAttachment(token: Long, name: String, mimeType: String, bytes: ByteArray): Int
    private external fun nativeStreamCover(token: Long): ByteArray?
    private external fun nativePacketSetData(token: Long, bytes: ByteArray): Int
    private external fun nativePacketSetHeaders(token: Long, headers: ByteArray): Int
    private external fun nativeFmtSetMetadata(token: Long, key: String, value: String?): Int
    private external fun nativeBorrowedRelease(token: Long, kind: Int)
    private external fun nativeStreamIndex(token: Long): Int
    private external fun nativeStreamCodecPar(token: Long): Long
    private external fun nativeStreamDuration(token: Long): Long
    private external fun nativeStreamStartTime(token: Long): Long
    private external fun nativeStreamMetadata(token: Long): Long
    private external fun nativeStreamHasAlpha(token: Long): Boolean
    private external fun nativeStreamTimeBase(token: Long): Long
    private external fun nativeStreamFrameRate(token: Long): Long
    private external fun nativeStreamSetTimeBase(token: Long, n: Int, d: Int)
    private external fun nativeStreamDiscard(token: Long, discard: Boolean)
    private external fun nativeStreamId(token: Long): Int
    private external fun nativeStreamSetId(token: Long, id: Int)
    private external fun nativeStreamNbFrames(token: Long): Long
    private external fun nativeStreamDisposition(token: Long): Int
    private external fun nativeStreamRotation(token: Long): Int
    private external fun nativeStreamMirrored(token: Long): Int
    private external fun nativeDictNext(token: Long, previous: Long): Long
    private external fun nativeDictKey(token: Long): String?
    private external fun nativeDictValue(token: Long): String?
    private external fun nativeDictValueBytes(token: Long): ByteArray?
    private external fun nativeCodecParType(token: Long): Int
    private external fun nativeCodecParId(token: Long): Int
    private external fun nativeCodecParBitrate(token: Long): Long
    private external fun nativeCodecParFieldOrder(token: Long): Int
    private external fun nativeCodecParVideoDelay(token: Long): Int
    private external fun nativeFmtBitrate(token: Long): Long
    private external fun nativeCodecParWidth(token: Long): Int
    private external fun nativeCodecParHeight(token: Long): Int
    private external fun nativeCodecParFormat(token: Long): Int
    private external fun nativeCodecParProfile(token: Long): Int
    private external fun nativeCodecParLevel(token: Long): Int
    private external fun nativeCodecParColorSpace(token: Long): Int
    private external fun nativeCodecParColorPrimaries(token: Long): Int
    private external fun nativeCodecParColorTransfer(token: Long): Int
    private external fun nativeCodecParColorRange(token: Long): Int
    private external fun nativeCodecParChromaLocation(token: Long): Int
    private external fun nativeCodecParAlphaMode(token: Long): Int
    private external fun nativeCodecParBitDepth(token: Long): Int
    private external fun nativeCodecParChromaSubsampling(token: Long): Int
    private external fun nativeCodecParSampleRate(token: Long): Int
    private external fun nativeCodecParChannels(token: Long): Int
    private external fun nativeCodecParExtradata(token: Long): ByteArray?
    private external fun nativeCodecParSar(token: Long): Long
    private external fun nativeCodecParChannelLayoutText(token: Long): String?
    private external fun nativeCodecParBitsPerSample(token: Long): Int
    private external fun nativeCodecParSeekPreroll(token: Long): Int
    private external fun nativeCodecParInitialPadding(token: Long): Int
    private external fun nativeCodecParProfileName(token: Long): String?
    private external fun nativeCodecParChannelLayout(token: Long): Long
    private external fun nativeCodecParHdr(token: Long): IntArray?
    private external fun nativeCodecParReplayGain(token: Long): IntArray?
    private external fun nativeCodecParDoviConfig(token: Long): IntArray?
    private external fun nativeCodecParCropping(token: Long): IntArray?
    private external fun nativeCodecParSpherical(token: Long): IntArray?
    private external fun nativeCodecParStereo3d(token: Long): IntArray?
    private external fun nativeCodecParViews(token: Long): IntArray?
    private external fun nativeCodecParAudioFrameSamples(token: Long, frameBytes: Int): Int
    private external fun nativeCodecParFromContext(parameters: Long, context: Long): Int
    private external fun nativeCodecParCopy(destination: Long, source: Long): Int
    private external fun nativeCodecParCopyDisplayMatrix(destination: Long, source: Long): Int

    private external fun nativeFindDecoderById(id: Int): Long
    private external fun nativeFindDecoderByName(name: String): Long
    private external fun nativeFindEncoderByName(name: String): Long
    private external fun nativeCodecId(token: Long): Int
    private external fun nativeCodecHasHwaccel(token: Long, type: String): Int
    private external fun nativeHwDecodeSupport(id: Int, type: String, width: Int, height: Int, profile: String?): Int
    private external fun nativeCodecIdName(id: Int): String
    private external fun nativeCodecIdByName(name: String): Int
    private external fun nativeFindEncoderById(id: Int): Long
    private external fun nativeCodecName(token: Long): String?
    private external fun nativeCodecRelease(token: Long)
    private external fun nativeCodecCtxAlloc(codec: Long): Long
    private external fun nativeCodecCtxFree(token: Long)
    private external fun nativeCodecCtxFromPar(context: Long, parameters: Long): Int
    private external fun nativeCodecParDescribe(token: Long, codec: String, extradata: ByteArray, facts: IntArray): Int
    private external fun nativeCodecCtxDescribe(token: Long, codec: String, extradata: ByteArray, facts: IntArray): Int
    private external fun nativeCodecCtxOpen(context: Long, codec: Long): Int
    private external fun nativeCodecCtxSetOpt(context: Long, key: String, value: String?): Int
    private external fun nativeCodecCtxUseHwDevice(context: Long, type: String, device: String?): Int
    private external fun nativeCodecCtxUseVideoToolboxFrames(context: Long, swFormat: Int): Int
    private external fun nativeCodecCtxUseHwFrames(context: Long, like: Long): Int
    private external fun nativeCodecCtxAddFallback(context: Long, fallback: Long): Int
    private external fun nativeCodecCtxRouteState(context: Long): Int
    private external fun nativeCodecCtxIsDamage(context: Long, code: Int): Boolean
    private external fun nativeCodecCtxSendPacket(context: Long, packet: Long): Int
    private external fun nativeCodecCtxReceiveFrame(context: Long, frame: Long): Int
    private external fun nativeCodecCtxFlush(context: Long)
    private external fun nativeCodecCtxLimitPictures(context: Long, maxPixels: Int): Int
    private external fun nativeCodecCtxSetThreads(context: Long, count: Int, frameLevel: Boolean)
    private external fun nativeCodecCtxSetLowDelay(context: Long, enabled: Boolean)
    private external fun nativeCodecCtxSendFrame(context: Long, frame: Long): Int
    private external fun nativeCodecCtxSendKeyframe(context: Long, frame: Long): Int
    private external fun nativeCodecCtxChangeBitRate(context: Long, bitsPerSecond: Long): Int
    private external fun nativeCodecCtxStatsOut(context: Long): String?
    private external fun nativeCodecCtxSetStatsIn(context: Long, stats: String): Int
    private external fun nativeCodecTakes(codec: Long, what: Int): LongArray
    private external fun nativeStreamGuessFrameRate(stream: Long): Long
    private external fun nativeStreamSampleAspectRatio(stream: Long): Long
    private external fun nativeCodecCtxReceivePacket(context: Long, packet: Long): Int
    private external fun nativeCodecCtxSetVideo(context: Long, width: Int, height: Int, format: Int, frn: Int, frd: Int, tbn: Int, tbd: Int, bitrate: Long, gop: Int)
    private external fun nativeCodecCtxSetAudio(context: Long, rate: Int, format: Int, channels: Int, bitrate: Long)
    private external fun nativeCodecFirstSampleFormat(codec: Long): Int
    private external fun nativeCodecCtxFrameSize(context: Long): Int
    private external fun nativeCodecCtxSampleRate(context: Long): Int
    private external fun nativeCodecCtxChannels(context: Long): Int
    private external fun nativeCodecCtxTimeBase(context: Long): Long
    private external fun nativeCodecCtxGlobalHeader(context: Long)
    private external fun nativeSubtitleDecoderOpen(fmtToken: Long, streamIndex: Int, realTime: Boolean, characterSet: String?, maxPixels: Int): Long
    private external fun nativeSubtitleDecode(context: Long, packet: Long): Long
    private external fun nativeCaptionDecoderOpen(channel: Int, realTime: Boolean): Long
    private external fun nativeCaptionDecode(context: Long, captions: ByteArray, ptsMicros: Long): Long
    private external fun nativeSubtitleInfo(token: Long): LongArray
    private external fun nativeSubtitleRect(token: Long, index: Int): IntArray
    private external fun nativeSubtitleRectRgba(token: Long, index: Int): ByteArray
    private external fun nativeSubtitleHeader(token: Long): String?
    private external fun nativeSubtitleRectText(token: Long, index: Int): String?
    private external fun nativeSubtitleFree(token: Long)
    private external fun nativeSubtitleConverterOpen(fmtToken: Long, streamIndex: Int, codec: String, characterSet: String?, parToken: Long): Long
    private external fun nativeSubtitleConverterConvert(token: Long, inPacket: Long, outPacket: Long): Int
    private external fun nativeSubtitleConverterFree(token: Long)
    private external fun nativePacketParserOpen(parToken: Long): Long
    private external fun nativePacketParserRead(token: Long, packet: Long, outFields: IntArray)
    private external fun nativePacketParserFree(token: Long)
    private external fun nativePacketFilterOpen(parToken: Long, num: Int, den: Int, after: Long, name: String, options: String): Long
    private external fun nativePacketFilterSend(token: Long, packet: Long): Int
    private external fun nativePacketFilterReceive(token: Long, packet: Long): Int
    private external fun nativePacketFilterTimeBase(token: Long, outFields: IntArray)
    private external fun nativePacketFilterDescribe(token: Long, stream: Long): Int
    private external fun nativePacketFilterFree(token: Long)
    private external fun nativeCodecCtxSetColor(context: Long, primaries: Int, transfer: Int, matrix: Int, range: Int, chromaLocation: Int): Int
    private external fun nativeCodecCtxSetSar(context: Long, num: Int, den: Int): Int
    private external fun nativeCodecCtxSetChannelLayout(context: Long, mask: Long): Int
    private external fun nativeCodecCtxChannelLayout(context: Long): Long
    private external fun nativeCodecCtxAddMastering(context: Long, values: IntArray, flags: Int): Int
    private external fun nativeCodecCtxAddLight(context: Long, maxCll: Int, maxFall: Int): Int
    private external fun nativeCodecCtxPixelFormat(context: Long): Int
    private external fun nativeCodecCtxWidth(context: Long): Int
    private external fun nativeCodecCtxHeight(context: Long): Int

    private external fun nativeFrameAlloc(): Long
    private external fun nativeFrameFree(token: Long)
    private external fun nativeFramePts(token: Long): Long
    private external fun nativeFrameWidth(token: Long): Int
    private external fun nativeFrameHeight(token: Long): Int
    private external fun nativeFrameFormat(token: Long): Int
    private external fun nativeFrameIsKeyframe(token: Long): Boolean
    private external fun nativeFrameFieldOrder(token: Long): Int
    private external fun nativeFrameView(token: Long): Int
    private external fun nativeFrameIsDamaged(token: Long): Boolean
    private external fun nativeFrameCopyPlanes(token: Long): ByteArray
    private external fun nativeFramePlanesSize(token: Long): Int
    private external fun nativeFrameCopyPlanesDirect(token: Long, destination: java.nio.ByteBuffer, position: Int): Int
    private external fun nativeFrameSamplesToFloat(token: Long, channel: Int, destination: FloatArray, offset: Int, count: Int): Int
    private external fun nativeFramePlaneLayout(token: Long): IntArray?
    private external fun nativeFramePlaneBuffer(token: Long, plane: Int): java.nio.ByteBuffer?
    private external fun nativeFrameCopyPlanesInto(token: Long, destination: ByteArray): Int
    private external fun nativeFrameClosedCaptions(token: Long): ByteArray?
    private external fun nativeFrameSideData(token: Long, type: Int, index: Int): ByteArray?
    private external fun nativeFrameUnref(token: Long)
    private external fun nativeFrameClone(token: Long): Long
    private external fun nativeFrameConvertPixfmt(token: Long, format: Int): Long
    private external fun nativeFrameConvertDisplay(token: Long, format: Int, width: Int, height: Int): Long
    private external fun nativeFrameConvertForEncoder(token: Long, context: Long): Long
    private external fun nativeFrameSuitsEncoder(token: Long, context: Long): Boolean
    private external fun nativeFrameEncodeImage(
        token: Long, codec: Long, maxWidth: Int, maxHeight: Int, quality: Int, square: Boolean, upright: Boolean,
    ): ByteArray
    private external fun nativeFrameDuration(token: Long): Long
    private external fun nativeFrameSampleCount(token: Long): Int
    private external fun nativeFrameSampleRate(token: Long): Int
    private external fun nativeFrameChannels(token: Long): Int
    private external fun nativeFrameChannelLayoutText(token: Long): String?
    private external fun nativeFrameChannelLayout(token: Long): Long
    private external fun nativeFrameHdr(token: Long): IntArray?
    private external fun nativeFrameColorRange(token: Long): Int
    private external fun nativeFrameColorSpace(token: Long): Int
    private external fun nativeFrameColorPrimaries(token: Long): Int
    private external fun nativeFrameColorTransfer(token: Long): Int
    private external fun nativeFrameChromaLocation(token: Long): Int
    private external fun nativeFrameAlphaMode(token: Long): Int
    private external fun nativeFrameMetadata(token: Long): Long
    private external fun nativeFrameSampleAspectRatio(token: Long): Long
    private external fun nativeFrameIsHardware(token: Long): Boolean
    private external fun nativeFrameCropLeft(token: Long): Int
    private external fun nativeFrameCropTop(token: Long): Int
    private external fun nativeFrameHwDownload(source: Long, destination: Long): Int
    private external fun nativeFrameHwUpload(like: Long, source: Long, destination: Long): Int
    private external fun nativeFrameHwPool(destination: Long, type: String, device: String?, swFormat: Int, width: Int, height: Int): Int
    private external fun nativeFrameHdrMessage(token: Long, message: Int): ByteArray?
    private external fun nativeFrameApplyGainMap(token: Long, map: Long, numbers: ByteArray): Long
    private external fun nativeFrameHdr10Plus(token: Long): IntArray?
    private external fun nativeFrameDoviMetadata(token: Long): IntArray?
    private external fun nativeFrameDoviRpu(token: Long): IntArray?
    private external fun nativeFrameDoviComposePrepare(source: Long, destination: Long): Int
    private external fun nativeFrameDoviComposeRows(source: Long, destination: Long, rowStart: Int, rowEnd: Int): Int
    private external fun nativeFrameUseBestEffort(token: Long)
    private external fun nativeFrameSetPts(token: Long, value: Long)
    private external fun nativeFrameSetDuration(token: Long, value: Long)
    private external fun nativeFrameSetColor(token: Long, primaries: Int, transfer: Int, matrix: Int, range: Int, chromaLocation: Int): Int
    private external fun nativeFrameSetSar(token: Long, num: Int, den: Int): Int
    private external fun nativeFrameSetFormat(token: Long, value: Int)
    private external fun nativeFrameSetWidth(token: Long, value: Int)
    private external fun nativeFrameSetHeight(token: Long, value: Int)
    private external fun nativeFrameSetSampleRate(token: Long, value: Int)
    private external fun nativeFrameSetSampleCount(token: Long, value: Int)
    private external fun nativeFrameSetChannels(token: Long, value: Int)
    private external fun nativeFrameSetLayoutMask(token: Long, mask: Long): Int
    private external fun nativeFrameGetBuffer(token: Long, align: Int): Int
    private external fun nativeFrameVideoBytes(format: Int, width: Int, height: Int): Int
    private external fun nativeFrameFillVideo(token: Long, bytes: ByteArray): Int
    private external fun nativeFrameFillAudio(token: Long, bytes: ByteArray): Int

    private external fun nativeGraphBuildVideo(description: String, width: Int, height: Int, format: Int, tbn: Int, tbd: Int, frn: Int, frd: Int, sarn: Int, sard: Int, colorSpace: Int, colorRange: Int, chromaLocation: Int, alphaMode: Int): LongArray
    private external fun nativeGraphBuildVideoHw(description: String, like: Long, tbn: Int, tbd: Int, frn: Int, frd: Int): LongArray
    private external fun nativeGraphBuildAudio(description: String?, rate: Int, format: Int, channels: Int, tbn: Int, tbd: Int, outFormat: Int, outRate: Int, outChannels: Int, layout: String, outLayoutMask: Long): LongArray
    private external fun nativeGraphBuildVideoMulti(description: String, count: Int, widths: IntArray, heights: IntArray, formats: IntArray, tbns: IntArray, tbds: IntArray, frns: IntArray, frds: IntArray, sarns: IntArray, sards: IntArray, spaces: IntArray, ranges: IntArray, chromas: IntArray, alphas: IntArray): LongArray
    private external fun nativeGraphBuildAudioMulti(description: String?, count: Int, rates: IntArray, formats: IntArray, channels: IntArray, tbns: IntArray, tbds: IntArray, outFormat: Int, outRate: Int, outChannels: Int, layouts: String, outLayoutMask: Long): LongArray
    private external fun nativeGraphFree(token: Long)
    private external fun nativeGraphSend(source: Long, frame: Long): Int
    private external fun nativeGraphReceive(sink: Long, frame: Long): Int
    private external fun nativeGraphFailedRequests(source: Long): Int
    private external fun nativeGraphSetFrameSize(sink: Long, size: Int)
    private external fun nativeGraphTimeBase(sink: Long): Long
    private external fun nativeGraphFrameRate(sink: Long): Long

    private data class Initialization(
        val gateStatus: Int,
        val report: FFmpegIdentity,
        val attachStatus: Int?,
    )

    /** Object construction itself does not load native code. The first identity/operation loads
     * the binary, refuses one of another release, and copies the full report. A rejected FFmpeg remains
     * readable through FFmpeg.identity; only an accepted one proceeds to the JavaVM handoff. */
    private val initialization: Initialization by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        JniLibrary.ensureLoaded()
        abiRefusal(nativeAbiVersion())?.let { throw FFmpegException(FFmpegError.Unsupported(0, it)) }
        val status = nativeInit()
        val report = parseIdentity(nativeIdentityReport())
        val attach = if (status == 0 && report.isAcceptable) {
            // FFmpeg prints every line until a sink is set, and this library starts silent.
            nativeSetLogLevel(FFmpegLog.QUIET)
            nativeAttachCurrentVm()
        } else {
            null
        }
        Initialization(status, report, attach)
    }
    internal val identity: FFmpegIdentity get() = initialization.report
    /** What FFmpeg answers once and never changes, so it crosses the bridge once. A refused library throws on each read. */
    private inline fun <T> constant(crossinline read: () -> T): Lazy<T> =
        lazy(LazyThreadSafetyMode.PUBLICATION) { checked { read() } }

    internal val configuration: String by constant { nativeConfiguration() }
    internal val errorEagain: Int by constant { nativeErrorEagain() }
    internal val errorEof: Int by constant { nativeErrorEof() }
    internal val mediaTypeVideo: Int by constant { nativeMediaTypeVideo() }
    internal val mediaTypeAudio: Int by constant { nativeMediaTypeAudio() }
    internal val mediaTypeSubtitle: Int by constant { nativeMediaTypeSubtitle() }
    internal val mediaTypeData: Int by constant { nativeMediaTypeData() }
    internal val mediaTypeAttachment: Int by constant { nativeMediaTypeAttachment() }
    internal val seekFlagBackward: Int by constant { nativeSeekFlagBackward() }
    internal val seekFlagAny: Int by constant { nativeSeekFlagAny() }

    internal fun requireCompatible() {
        val state = initialization
        if (state.gateStatus != 0 || !state.report.isAcceptable) {
            throw FFmpegException(FFmpegError.IncompatibleFFmpegRuntime(state.report))
        }
        val attach = state.attachStatus
        val accepted = if (JniLibrary.isAndroid) attach == JVM_OK
            else attach == JVM_OK || attach == JVM_UNSUPPORTED
        if (!accepted) {
            throw FFmpegException(FFmpegError.Internal("KiteFFmpeg JVM attach failed: status=$attach"))
        }
    }

    /** Serialised, so the C side resolves its callback once and the two halves agree on the level. */
    @Synchronized
    internal fun setLogSink(level: FFmpegLogLevel, sink: FFmpegLogSink?) {
        FFmpegLog.setSink(level, sink)
        applyLogLevel()
    }

    /** Adds a listener (#280); the registration it answers lowers the level again on close. */
    @Synchronized
    internal fun addLogListener(level: FFmpegLogLevel, listener: FFmpegLogSink): AutoCloseable {
        val receiver = FFmpegLog.addListener(level, listener)
        applyLogLevel()
        return LogListenerRegistration(receiver) { synchronized(this) { applyLogLevel() } }
    }

    /** FFmpeg logs at the most verbose receiver's level, or drops every line when none is left. */
    private fun applyLogLevel() {
        checked { nativeSetLogLevel(FFmpegLog.levelCode) }
    }

    /** Begins a capture of this thread's FFmpeg error lines (#170); false when none began. */
    internal fun logCaptureBegin(): Boolean = checked { nativeLogCaptureBegin() } == 0

    /** Ends this thread's innermost capture; the bridge hands three entries a line and frees it. */
    internal fun logCaptureEnd(): List<FFmpegLogLine> {
        val flat = checked { nativeLogCaptureEnd() } ?: return emptyList()
        return (0 until flat.size / 3).map { line ->
            FFmpegLogLine(
                level = FFmpegLogLevel.of(flat[line * 3]?.toIntOrNull() ?: FFmpegLogLevel.Error.code),
                component = flat[line * 3 + 1].orEmpty(),
                message = flat[line * 3 + 2].orEmpty(),
            )
        }
    }

    /** Called by kj_abi.c for every FFmpeg log line at the installed level, on the thread that logged. */
    @JvmStatic
    private fun onNativeLog(level: Int, component: String, message: String) {
        FFmpegLog.deliver(level, component, message)
    }

    internal fun hasDecoder(name: String) = checked { nativeHasDecoder(name.forCArgument()) }
    internal fun hasEncoder(name: String) = checked { nativeHasEncoder(name.forCArgument()) }
    internal fun hasFilter(name: String) = checked { nativeHasFilter(name.forCArgument()) }
    internal fun liveHandles() = checked { nativeLiveHandles() }
    internal fun rescaleQ(value: Long, source: Rational, destination: Rational) = checked { nativeRescaleQ(value, source.num, source.den, destination.num, destination.den) }
    private val pixelFormatNames = arrayOfNulls<String>(FORMAT_NAMES)
    private val sampleFormatNames = arrayOfNulls<String>(FORMAT_NAMES)

    /** The name of the format [value], which every frame asks for, so [names] keeps it after the first read. */
    private inline fun formatName(names: Array<String?>, value: Int, read: () -> String?): String? =
        names.getOrNull(value) ?: checked { read() }?.also { if (value in names.indices) names[value] = it }

    internal fun pixelFormatName(value: Int) = formatName(pixelFormatNames, value) { nativePixelFormatName(value) }
    internal fun pixelFormatValue(name: String) = checked { nativePixelFormatValue(name.forCArgument()) }
    internal fun sampleFormatName(value: Int) = formatName(sampleFormatNames, value) { nativeSampleFormatName(value) }
    internal fun sampleFormatValue(name: String) = checked { nativeSampleFormatValue(name.forCArgument()) }
    internal fun codecIdName(id: Int) = checked { nativeCodecIdName(id) }
    internal fun codecIdByName(name: String) = checked { nativeCodecIdByName(name.forCArgument()) }
    internal fun findEncoderById(id: Int) = checked { nativeFindEncoderById(id) }
    internal fun codecName(token: Long): String? = checked { nativeCodecName(token) }
    internal fun strerror(code: Int) = checked { nativeStrerror(code) }

    internal fun packetAlloc() = token("packet allocation") { nativePacketAlloc() }
    internal fun packetFree(token: Long) = checked { nativePacketFree(token) }
    internal fun packetClone(token: Long) = token("packet clone") { nativePacketClone(token) }
    internal fun packetPts(token: Long) = checked { nativePacketPts(token) }
    internal fun packetDts(token: Long) = checked { nativePacketDts(token) }
    internal fun packetDuration(token: Long) = checked { nativePacketDuration(token) }
    internal fun packetStreamIndex(token: Long) = checked { nativePacketStreamIndex(token) }
    internal fun packetSize(token: Long) = checked { nativePacketSize(token) }
    internal fun packetIsKeyframe(token: Long) = checked { nativePacketIsKeyframe(token) }
    internal fun packetIsDiscard(token: Long) = checked { nativePacketIsDiscard(token) }
    internal fun packetIsDamaged(token: Long) = checked { nativePacketIsDamaged(token) }
    internal fun packetSkipStart(token: Long) = checked { nativePacketSkipStart(token) }
    internal fun packetSceneParameter(token: Long, kind: Int): ByteArray? = checked { nativePacketSceneParameter(token, kind) }
    internal fun packetSetSkipStart(token: Long, samples: Int) = checked { nativePacketSetSkipStart(token, samples) }
    internal fun packetPosition(token: Long) = checked { nativePacketPosition(token) }
    internal fun packetCaptureTime(token: Long) = checked { nativePacketCaptureTime(token) }
    internal fun packetUnref(token: Long) = checked { nativePacketUnref(token) }
    internal fun packetSetStreamIndex(token: Long, value: Int) = checked { nativePacketSetStreamIndex(token, value) }
    internal fun packetSetPts(token: Long, value: Long) = checked { nativePacketSetPts(token, value) }
    internal fun packetSetKeyframe(token: Long, keyframe: Boolean) = checked { nativePacketSetKeyframe(token, keyframe) }
    internal fun packetSetDts(token: Long, value: Long) = checked { nativePacketSetDts(token, value) }
    internal fun packetSetDuration(token: Long, value: Long) = checked { nativePacketSetDuration(token, value) }
    internal fun packetRescale(token: Long, source: Rational, destination: Rational) = checked { nativePacketRescale(token, source.num, source.den, destination.num, destination.den) }
    internal fun packetMoveRef(destination: Long, source: Long) = checked { nativePacketMoveRef(destination, source) }
    internal fun packetBytes(token: Long) = checked { nativePacketBytes(token) }
    internal fun packetSideData(token: Long, type: Int): ByteArray? = checked { nativePacketSideData(token, type) }
    internal fun packetCopyDirect(token: Long, destination: java.nio.ByteBuffer, position: Int): Int =
        checked { nativePacketCopyDirect(token, destination, position) }
    internal fun packetCopyInto(token: Long, destination: ByteArray, destinationOffset: Int, offset: Int, length: Int): Int =
        checked { nativePacketCopyInto(token, destination, destinationOffset, offset, length) }

    internal fun fmtOpenInput2(
        path: String,
        keys: Array<String>?,
        values: Array<String>?,
        unusedKeysOut: Array<String?>?,
        interruptToken: Long = 0L,
    ) = token("input open with options") {
        nativeFmtOpenInput2(path.forCArgument(), keys?.forCArguments(), values?.forCArguments(), unusedKeysOut, interruptToken)
    }
    internal fun fmtOpenInputIo(
        io: JniByteIo,
        seekable: Boolean,
        size: Long,
        url: String?,
        location: String?,
        mimeType: String?,
        opener: JniByteOpener?,
        keys: Array<String>?,
        values: Array<String>?,
        unusedKeysOut: Array<String?>?,
        interruptToken: Long = 0L,
    ) = token("custom io open") {
        nativeFmtOpenInputIo(
            io, seekable, size, url?.forCArgument(), location, mimeType?.forCArgument(), opener,
            keys?.forCArguments(), values?.forCArguments(), unusedKeysOut, interruptToken,
        )
    }
    internal fun fmtNestedIoAvailable(): Boolean = checked { nativeFmtNestedIoAvailable() }
    internal fun fmtAllocOutputIo(cb: JniByteSink, format: String) =
        token("custom io output") { nativeFmtAllocOutputIo(cb, format.forCArgument(), cb.seekable) }
    internal fun fmtFreeOutputIo(token: Long) = checked { nativeFmtFreeOutputIo(token) }
    internal fun fmtAllocOutputFiles(format: String, path: String, sink: JniFileSink?) =
        token("the files of a stream") { nativeFmtAllocOutputFiles(format.forCArgument(), path.forCArgument(), sink) }
    internal fun fmtOutputFilesError(token: Long) = checked { nativeFmtOutputFilesError(token) }
    internal fun fmtFreeOutputFiles(token: Long) = checked { nativeFmtFreeOutputFiles(token) }
    internal fun interruptNew() = token("interrupt cell") { nativeInterruptNew() }
    internal fun interruptRaise(token: Long) = checked { nativeInterruptRaise(token) }
    internal fun interruptFree(token: Long) = checked { nativeInterruptFree(token) }
    internal fun swrCreate(inRate: Int, inChannels: Int, inFormat: Int, outRate: Int, outChannels: Int, outFormat: Int, inLayout: String, outLayout: String) =
        token("resampler") { nativeSwrCreate(inRate, inChannels, inFormat, outRate, outChannels, outFormat, inLayout.forCArgument(), outLayout.forCArgument()) }
    internal fun swrConvertFrame(swrToken: Long, outToken: Long, inToken: Long) =
        checked { nativeSwrConvertFrame(swrToken, outToken, inToken) }
    internal fun swrFree(token: Long) = checked { nativeSwrFree(token) }
    internal fun swrDefaultLayoutMask(channels: Int): Long = checked { nativeSwrDefaultLayoutMask(channels) }
    internal fun layoutMaskOf(layout: String): Long = checked { nativeLayoutMaskOf(layout) }
    internal fun layoutMix(from: Long, to: Long): ByteArray = checked { nativeLayoutMix(from, to) }
    internal fun componentNames(kind: Int): String = checked { nativeComponentNames(kind) }
    internal fun componentOptions(kind: Int, name: String): String? = checked { nativeComponentOptions(kind, name.forCArgument()) }
    internal fun streamSetMetadata(token: Long, key: String, value: String) = checked { nativeStreamSetMetadata(token, key, value) }
    internal fun streamSetDisposition(token: Long, bits: Int) = checked { nativeStreamSetDisposition(token, bits) }
    internal fun streamSetFieldOrder(token: Long, frameToken: Long) = checked { nativeStreamSetFieldOrder(token, frameToken) }
    internal fun streamCopyIdentity(dstToken: Long, srcToken: Long) = checked { nativeStreamCopyIdentity(dstToken, srcToken) }
    internal fun streamSetSar(token: Long, sar: Rational) = checked { nativeStreamSetSar(token, sar.num, sar.den) }
    internal fun streamSetAvgFrameRate(token: Long, rate: Rational) = checked { nativeStreamSetAvgFrameRate(token, rate.num, rate.den) }
    internal fun fmtAddChapter(
        fmtToken: Long,
        id: Long,
        startMicros: Long,
        endMicros: Long,
        keys: Array<String>?,
        values: Array<String>?,
    ) = checked { nativeFmtAddChapter(fmtToken, id, startMicros, endMicros, keys, values) }
    internal fun fmtCloseInputIo(token: Long) = checked { nativeFmtCloseInputIo(token) }
    internal fun fmtInterrupt(token: Long) = checked { nativeFmtInterrupt(token) }
    internal fun fmtCut(token: Long): Boolean = checked { nativeFmtCut(token) } == 1
    internal fun fmtReadState(token: Long): Int = checked { nativeFmtReadState(token) }
    internal fun fmtChapterCount(token: Long) = checked { nativeFmtChapterCount(token) }
    internal fun fmtChapterGet(token: Long, index: Int, outFields: LongArray) = checked { nativeFmtChapterGet(token, index, outFields) }
    internal fun fmtChapterMetadata(token: Long, index: Int) = checked { nativeFmtChapterMetadata(token, index) }
    internal fun fmtProgramCount(token: Long) = checked { nativeFmtProgramCount(token) }
    internal fun fmtProgramGet(token: Long, index: Int, outFields: IntArray) = checked { nativeFmtProgramGet(token, index, outFields) }
    internal fun fmtProgramStream(token: Long, index: Int, position: Int) = checked { nativeFmtProgramStream(token, index, position) }
    internal fun fmtProgramMetadata(token: Long, index: Int) = checked { nativeFmtProgramMetadata(token, index) }
    internal fun fmtExportedBytes(token: Long, name: String) = checked { nativeFmtExportedBytes(token, name) }
    internal fun fmtStreamGroups(token: Long): ByteArray? = checked { nativeFmtStreamGroups(token) }
    internal fun fmtCloseInput(token: Long) = checked { nativeFmtCloseInput(token) }
    internal fun fmtFindStreamInfo(token: Long, maxPixels: Int = 0) = checked { nativeFmtFindStreamInfo(token, maxPixels) }
    internal fun fmtNbStreams(token: Long) = checked { nativeFmtNbStreams(token) }
    internal fun fmtStream(token: Long, index: Int) = token("stream lookup") { nativeFmtStream(token, index) }
    internal fun fmtDuration(token: Long) = checked { nativeFmtDurationMicros(token) }
    internal fun fmtReadProgress(token: Long) = checked { nativeFmtReadProgress(token) }
    internal fun fmtDurationOrigin(token: Long) = checked { nativeFmtDurationOrigin(token) }
    internal fun fmtReadFrame(token: Long, packet: Long) = checked { nativeFmtReadFrame(token, packet) }
    internal fun fmtSeekMicros(token: Long, stream: Int, micros: Long) = checked { nativeFmtSeekMicros(token, stream, micros) }
    internal fun fmtReadPause(token: Long) = checked { nativeFmtReadPause(token) }
    internal fun fmtReadPlay(token: Long) = checked { nativeFmtReadPlay(token) }
    internal fun fmtTakeTagChanges(token: Long, streamIndex: Int) = checked { nativeFmtTakeTagChanges(token, streamIndex) }
    internal fun fmtLayoutStamp(token: Long) = checked { nativeFmtLayoutStamp(token) }

    /** The two answers of [fmtTakeTagChanges], `KC_TAGS_CONTAINER` and `KC_TAGS_STREAM` (#135). */
    internal const val TAGS_CONTAINER = 1
    internal const val TAGS_STREAM = 2
    internal fun fmtSetOpt(token: Long, key: String, value: String?) = checked { nativeFmtSetOpt(token, key.forCArgument(), value?.forCArgument()) }
    internal fun fmtStartTime(token: Long) = checked { nativeFmtStartTime(token) }
    internal fun fmtInputName(token: Long) = checked { nativeFmtInputName(token) ?: "" }
    internal fun fmtIsSeekable(token: Long) = checked { nativeFmtIsSeekable(token) }
    internal fun fmtIndexCount(token: Long, stream: Int) = checked { nativeFmtIndexCount(token, stream) }
    internal fun fmtSize(token: Long): Long = checked { nativeFmtSize(token) }
    internal fun fmtProtectionInfo(token: Long, stream: Int): ByteArray? = checked { nativeFmtProtectionInfo(token, stream) }
    internal fun fmtNextKeyframe(token: Long, stream: Int, from: Int, outFields: LongArray) = checked { nativeFmtNextKeyframe(token, stream, from, outFields) }
    internal fun fmtReadAt(token: Long, position: Long, size: Int) = checked { nativeFmtReadAt(token, position, size) }
    internal fun fmtCanSeekToByte(token: Long) = checked { nativeFmtCanSeekToByte(token) }
    internal fun fmtSeekFile(token: Long, stream: Int, min: Long, target: Long, max: Long, flags: Int) = checked { nativeFmtSeekFile(token, stream, min, target, max, flags) }
    internal fun fmtMetadata(token: Long) = checked { nativeFmtMetadata(token) }
    internal fun fmtAllocOutput(path: String?, format: String?) = token("output allocation") { nativeFmtAllocOutput(path?.forCArgument(), format?.forCArgument()) }
    /** Returns the close result: negative when the final flush or file close failed. */
    internal fun fmtFreeOutput(token: Long): Int = checked { nativeFmtFreeOutput(token) }
    internal fun fmtNewStream(format: Long, codec: Long = 0) = token("output stream allocation") { nativeFmtNewStream(format, codec) }
    internal fun fmtAvoidNegativeTs(token: Long) = checked { nativeFmtAvoidNegativeTs(token) }
    internal fun fmtMuxerName(token: Long): String? = checked { nativeFmtMuxerName(token) }
    internal fun fmtIsNofile(token: Long): Boolean = checked { nativeFmtIsNofile(token) } == 1
    internal fun fmtSetOutputInterrupt(token: Long, cell: Long): Unit = checked { nativeFmtSetOutputInterrupt(token, cell) }
    internal fun streamSampleAspectRatio(token: Long): Rational = unpackRational(checked { nativeStreamSampleAspectRatio(token) })
    internal fun streamGuessFrameRate(token: Long): Rational = unpackRational(checked { nativeStreamGuessFrameRate(token) })
    internal fun streamIsChapterText(token: Long): Boolean = checked { nativeStreamIsChapterText(token) } == 1
    internal fun muxerHolds(format: String, codec: String): Int =
        checked { nativeMuxerHolds(format.forCArgument(), codec.forCArgument()) }
    internal fun fmtWriteHeader(token: Long) = checked { nativeFmtWriteHeader(token) }
    internal fun fmtWriteFrame(token: Long, packet: Long) = checked { nativeFmtWriteFrame(token, packet) }
    internal fun fmtWriteTrailer(token: Long) = checked { nativeFmtWriteTrailer(token) }
    internal fun fmtGlobalHeader(token: Long) = checked { nativeFmtGlobalHeader(token) }
    internal fun fmtDtsStep(token: Long) = checked { nativeFmtDtsStep(token) }
    internal fun fmtClockRestarts(token: Long) = checked { nativeFmtClockRestarts(token) }
    internal fun fmtGeneratePts(token: Long) = checked { nativeFmtGeneratePts(token) }
    internal fun codecParSetInitialPadding(token: Long, samples: Int) = checked { nativeCodecParSetInitialPadding(token, samples) }
    internal fun codecParSetExtradata(token: Long, bytes: ByteArray) = checked { nativeCodecParSetExtradata(token, bytes) }
    internal fun streamSetCover(token: Long, codec: String, width: Int, height: Int) = checked { nativeStreamSetCover(token, codec, width, height) }
    internal fun streamSetAttachment(token: Long, name: String, mimeType: String, bytes: ByteArray) =
        checked { nativeStreamSetAttachment(token, name.forCArgument(), mimeType.forCArgument(), bytes) }
    internal fun streamCover(token: Long): ByteArray? = checked { nativeStreamCover(token) }
    internal fun packetSetData(token: Long, bytes: ByteArray) = checked { nativePacketSetData(token, bytes) }
    internal fun packetSetHeaders(token: Long, headers: ByteArray) = checked { nativePacketSetHeaders(token, headers) }
    internal fun fmtSetMetadata(token: Long, key: String, value: String?) = checked { nativeFmtSetMetadata(token, key, value) }
    internal fun borrowedRelease(token: Long, kind: Int) = checked { nativeBorrowedRelease(token, kind) }
    internal fun streamIndex(token: Long) = checked { nativeStreamIndex(token) }
    internal fun streamCodecPar(token: Long) = token("stream codec parameters") { nativeStreamCodecPar(token) }
    internal fun streamDuration(token: Long) = checked { nativeStreamDuration(token) }
    internal fun streamStartTime(token: Long) = checked { nativeStreamStartTime(token) }
    internal fun streamMetadata(token: Long) = checked { nativeStreamMetadata(token) }
    internal fun streamHasAlpha(token: Long) = checked { nativeStreamHasAlpha(token) }
    internal fun streamTimeBase(token: Long) = unpackRational(checked { nativeStreamTimeBase(token) })
    internal fun streamFrameRate(token: Long) = unpackRational(checked { nativeStreamFrameRate(token) })
    internal fun streamSetTimeBase(token: Long, value: Rational) = checked { nativeStreamSetTimeBase(token, value.num, value.den) }
    internal fun streamDiscard(token: Long, discard: Boolean) = checked { nativeStreamDiscard(token, discard) }
    internal fun streamId(token: Long) = checked { nativeStreamId(token) }
    internal fun streamSetId(token: Long, id: Int): Unit = checked { nativeStreamSetId(token, id) }
    internal fun streamNbFrames(token: Long) = checked { nativeStreamNbFrames(token) }
    internal fun streamDisposition(token: Long) = checked { nativeStreamDisposition(token) }
    internal fun streamRotation(token: Long) = checked { nativeStreamRotation(token) }
    internal fun streamMirrored(token: Long) = checked { nativeStreamMirrored(token) } != 0
    internal fun dictNext(token: Long, previous: Long) = checked { nativeDictNext(token, previous) }
    internal fun dictKey(token: Long) = checked { nativeDictKey(token) ?: "" }
    internal fun dictValueBytes(token: Long) = checked { nativeDictValueBytes(token) ?: ByteArray(0) }
    internal fun dictValue(token: Long) = checked { nativeDictValue(token) ?: "" }
    internal fun codecParType(token: Long) = checked { nativeCodecParType(token) }
    internal fun codecParId(token: Long) = checked { nativeCodecParId(token) }
    internal fun codecParBitrate(token: Long) = checked { nativeCodecParBitrate(token) }

    internal fun codecParFieldOrder(token: Long) = checked { nativeCodecParFieldOrder(token) }
    internal fun codecParVideoDelay(token: Long) = checked { nativeCodecParVideoDelay(token) }

    internal fun fmtBitrate(token: Long) = checked { nativeFmtBitrate(token) }
    internal fun codecParWidth(token: Long) = checked { nativeCodecParWidth(token) }
    internal fun codecParHeight(token: Long) = checked { nativeCodecParHeight(token) }
    internal fun codecParFormat(token: Long) = checked { nativeCodecParFormat(token) }
    internal fun codecParProfile(token: Long) = checked { nativeCodecParProfile(token) }
    internal fun codecParLevel(token: Long) = checked { nativeCodecParLevel(token) }
    internal fun codecParColorSpace(token: Long) = checked { nativeCodecParColorSpace(token) }
    internal fun codecParColorPrimaries(token: Long) = checked { nativeCodecParColorPrimaries(token) }
    internal fun codecParColorTransfer(token: Long) = checked { nativeCodecParColorTransfer(token) }
    internal fun codecParColorRange(token: Long) = checked { nativeCodecParColorRange(token) }
    internal fun codecParChromaLocation(token: Long) = checked { nativeCodecParChromaLocation(token) }
    internal fun codecParAlphaMode(token: Long) = checked { nativeCodecParAlphaMode(token) }
    internal fun codecParBitDepth(token: Long) = checked { nativeCodecParBitDepth(token) }
    internal fun codecParChromaSubsampling(token: Long) = checked { nativeCodecParChromaSubsampling(token) }
    internal fun codecParSampleRate(token: Long) = checked { nativeCodecParSampleRate(token) }
    internal fun codecParChannels(token: Long) = checked { nativeCodecParChannels(token) }
    internal fun codecParExtradata(token: Long) = checked { nativeCodecParExtradata(token) }
    internal fun codecParSar(token: Long) = unpackRational(checked { nativeCodecParSar(token) })
    internal fun codecParBitsPerSample(token: Long): Int = checked { nativeCodecParBitsPerSample(token) }
    internal fun codecParSeekPreroll(token: Long): Int = checked { nativeCodecParSeekPreroll(token) }
    internal fun codecParInitialPadding(token: Long): Int = checked { nativeCodecParInitialPadding(token) }
    internal fun codecParProfileName(token: Long): String? = checked { nativeCodecParProfileName(token) }
    internal fun codecParChannelLayoutText(token: Long): String? = checked { nativeCodecParChannelLayoutText(token) }
    internal fun codecParChannelLayout(token: Long) = checked { nativeCodecParChannelLayout(token) }
    internal fun codecParHdr(token: Long): HdrMetadata? = hdrFromInts(checked { nativeCodecParHdr(token) })
    internal fun codecParReplayGain(token: Long): ReplayGain? = checked { nativeCodecParReplayGain(token) }?.let(::replayGainOf)
    internal fun codecParDolbyVision(token: Long): DolbyVisionConfig? =
        checked { nativeCodecParDoviConfig(token) }?.let(::dolbyVisionConfigOf)
    internal fun codecParCrop(token: Long): VideoCrop? = checked { nativeCodecParCropping(token) }?.let(::videoCropOf)
    internal fun codecParSpherical(token: Long): SphericalMapping? = checked { nativeCodecParSpherical(token) }?.let(::sphericalMappingOf)
    internal fun codecParStereo3d(token: Long): Stereo3D? = checked { nativeCodecParStereo3d(token) }?.let(::stereo3dOf)
    internal fun codecParViews(token: Long): List<VideoView> = checked { nativeCodecParViews(token) }?.let(::videoViewsOf).orEmpty()
    internal fun codecParAudioFrameSamples(token: Long, frameBytes: Int) = checked { nativeCodecParAudioFrameSamples(token, frameBytes) }
    internal fun codecParFromContext(parameters: Long, context: Long) = checked { nativeCodecParFromContext(parameters, context) }
    internal fun codecParCopy(destination: Long, source: Long) = checked { nativeCodecParCopy(destination, source) }
    internal fun codecParCopyDisplayMatrix(destination: Long, source: Long) = checked { nativeCodecParCopyDisplayMatrix(destination, source) }

    internal fun findDecoderById(id: Int) = checked { nativeFindDecoderById(id) }
    internal fun findDecoderByName(name: String) = checked { nativeFindDecoderByName(name.forCArgument()) }
    internal fun findEncoderByName(name: String) = checked { nativeFindEncoderByName(name.forCArgument()) }
    internal fun codecId(token: Long) = checked { nativeCodecId(token) }
    internal fun codecHasHwaccel(token: Long, type: String): Boolean = checked { nativeCodecHasHwaccel(token, type.forCArgument()) } != 0
    internal fun hwDecodeSupport(id: Int, type: String, width: Int, height: Int, profile: String?): Int =
        checked { nativeHwDecodeSupport(id, type.forCArgument(), width, height, profile?.forCArgument()) }
    internal fun codecRelease(token: Long) = checked { nativeCodecRelease(token) }
    internal fun codecCtxAlloc(codec: Long) = token("codec context allocation") { nativeCodecCtxAlloc(codec) }
    internal fun codecCtxFree(token: Long) = checked { nativeCodecCtxFree(token) }
    internal fun codecParDescribe(token: Long, codec: String, extradata: ByteArray, facts: IntArray): Int =
        checked { nativeCodecParDescribe(token, codec.forCArgument(), extradata, facts) }
    internal fun codecCtxDescribe(token: Long, codec: String, extradata: ByteArray, facts: IntArray): Int =
        checked { nativeCodecCtxDescribe(token, codec.forCArgument(), extradata, facts) }
    internal fun codecCtxFromPar(context: Long, parameters: Long) = checked { nativeCodecCtxFromPar(context, parameters) }
    internal fun codecCtxOpen(context: Long, codec: Long) = checked { nativeCodecCtxOpen(context, codec) }
    internal fun codecCtxSetOpt(context: Long, key: String, value: String?) = checked { nativeCodecCtxSetOpt(context, key.forCArgument(), value?.forCArgument()) }
    internal fun codecCtxUseHwDevice(context: Long, type: String, device: String?) =
        checked { nativeCodecCtxUseHwDevice(context, type.forCArgument(), device?.forCArgument()) }
    internal fun codecCtxUseVideoToolboxFrames(context: Long, swFormat: Int) = checked { nativeCodecCtxUseVideoToolboxFrames(context, swFormat) }
    internal fun codecCtxUseHwFrames(context: Long, like: Long) = checked { nativeCodecCtxUseHwFrames(context, like) }
    internal fun codecCtxAddFallback(context: Long, fallback: Long) = checked { nativeCodecCtxAddFallback(context, fallback) }
    internal fun codecCtxRouteState(context: Long) = checked { nativeCodecCtxRouteState(context) }
    /** Whether a send or a receive that answered [code] met damage that the decoder can go on after (#327). */
    internal fun codecCtxIsDamage(context: Long, code: Int) = checked { nativeCodecCtxIsDamage(context, code) }
    internal fun codecCtxSendPacket(context: Long, packet: Long) = checked { nativeCodecCtxSendPacket(context, packet) }
    internal fun codecCtxReceiveFrame(context: Long, frame: Long) = checked { nativeCodecCtxReceiveFrame(context, frame) }
    internal fun codecCtxFlush(context: Long) = checked { nativeCodecCtxFlush(context) }
    internal fun codecCtxLimitPictures(context: Long, maxPixels: Int) = checked { nativeCodecCtxLimitPictures(context, maxPixels) }
    internal fun codecCtxSetThreads(context: Long, count: Int, frameLevel: Boolean) = checked { nativeCodecCtxSetThreads(context, count, frameLevel) }
    internal fun codecCtxSetLowDelay(context: Long, enabled: Boolean) = checked { nativeCodecCtxSetLowDelay(context, enabled) }
    internal fun codecCtxSendFrame(context: Long, frame: Long) = checked { nativeCodecCtxSendFrame(context, frame) }
    internal fun codecCtxChangeBitRate(context: Long, bitsPerSecond: Long) = checked { nativeCodecCtxChangeBitRate(context, bitsPerSecond) }
    internal fun codecCtxSendKeyframe(context: Long, frame: Long) = checked { nativeCodecCtxSendKeyframe(context, frame) }
    internal fun codecCtxStatsOut(context: Long): String? = checked { nativeCodecCtxStatsOut(context) }
    internal fun codecCtxSetStatsIn(context: Long, stats: String): Int = checked { nativeCodecCtxSetStatsIn(context, stats) }

    /** `KC_TAKES_SAMPLE_RATES`, `KC_TAKES_SAMPLE_FORMATS` and `KC_TAKES_CHANNEL_MASKS` of `kitecodec_helpers.h`. */
    internal const val TAKES_SAMPLE_RATES: Int = 0
    internal const val TAKES_SAMPLE_FORMATS: Int = 1
    internal const val TAKES_CHANNEL_MASKS: Int = 2
    internal fun codecTakes(codec: Long, what: Int): LongArray = checked { nativeCodecTakes(codec, what) }
    internal fun codecCtxReceivePacket(context: Long, packet: Long) = checked { nativeCodecCtxReceivePacket(context, packet) }
    internal fun codecCtxSetVideo(context: Long, width: Int, height: Int, format: Int, frameRate: Rational, timeBase: Rational, bitrate: Long, gop: Int) = checked { nativeCodecCtxSetVideo(context, width, height, format, frameRate.num, frameRate.den, timeBase.num, timeBase.den, bitrate, gop) }
    internal fun codecCtxSetAudio(context: Long, rate: Int, format: Int, channels: Int, bitrate: Long) = checked { nativeCodecCtxSetAudio(context, rate, format, channels, bitrate) }
    internal fun codecFirstSampleFormat(codec: Long) = checked { nativeCodecFirstSampleFormat(codec) }
    internal fun codecCtxFrameSize(context: Long) = checked { nativeCodecCtxFrameSize(context) }
    internal fun codecCtxSampleRate(context: Long) = checked { nativeCodecCtxSampleRate(context) }
    internal fun codecCtxChannels(context: Long) = checked { nativeCodecCtxChannels(context) }
    internal fun codecCtxTimeBase(context: Long) = unpackRational(checked { nativeCodecCtxTimeBase(context) })
    internal fun subtitleDecoderOpen(fmtToken: Long, streamIndex: Int, realTime: Boolean = false, characterSet: String? = null, maxPixels: Int = 0) =
        token("subtitle decoder") { nativeSubtitleDecoderOpen(fmtToken, streamIndex, realTime, characterSet?.forCArgument(), maxPixels) }
    internal fun subtitleDecode(context: Long, packet: Long) = checked { nativeSubtitleDecode(context, packet) }
    internal fun captionDecoderOpen(channel: Int, realTime: Boolean) =
        token("caption decoder") { nativeCaptionDecoderOpen(channel, realTime) }
    internal fun captionDecode(context: Long, captions: ByteArray, ptsMicros: Long) =
        checked { nativeCaptionDecode(context, captions, ptsMicros) }
    internal fun subtitleInfo(token: Long) = checked { nativeSubtitleInfo(token) }
    internal fun subtitleRect(token: Long, index: Int) = checked { nativeSubtitleRect(token, index) }
    internal fun subtitleRectRgba(token: Long, index: Int) = checked { nativeSubtitleRectRgba(token, index) }
    internal fun subtitleHeader(token: Long) = checked { nativeSubtitleHeader(token) }
    internal fun subtitleRectText(token: Long, index: Int) = checked { nativeSubtitleRectText(token, index) }
    internal fun subtitleFree(token: Long) = checked { nativeSubtitleFree(token) }
    internal fun subtitleConverterOpen(fmtToken: Long, streamIndex: Int, codec: String, characterSet: String?, parToken: Long) =
        token("subtitle converter") {
            nativeSubtitleConverterOpen(fmtToken, streamIndex, codec.forCArgument(), characterSet?.forCArgument(), parToken)
        }
    internal fun subtitleConverterConvert(token: Long, inPacket: Long, outPacket: Long) =
        checked { nativeSubtitleConverterConvert(token, inPacket, outPacket) }
    internal fun subtitleConverterFree(token: Long) = checked { nativeSubtitleConverterFree(token) }

    /** The parser's token, or 0 when this build has none for the codec. */
    internal fun packetParserOpen(parToken: Long) = checked { nativePacketParserOpen(parToken) }
    internal fun packetParserRead(token: Long, packet: Long, outFields: IntArray) = checked { nativePacketParserRead(token, packet, outFields) }
    internal fun packetParserFree(token: Long) = checked { nativePacketParserFree(token) }
    /** Opens a filter for the packets of [parToken], or for those of the filter [after] when that is not 0. */
    internal fun packetFilterOpen(parToken: Long, timeBase: Rational, after: Long, name: String, options: String): Long =
        checked { nativePacketFilterOpen(parToken, timeBase.num, timeBase.den, after, name, options) }
    /** A [packet] of 0 is the end of the stream. */
    internal fun packetFilterSend(token: Long, packet: Long): Int = checked { nativePacketFilterSend(token, packet) }
    internal fun packetFilterReceive(token: Long, packet: Long): Int = checked { nativePacketFilterReceive(token, packet) }
    internal fun packetFilterTimeBase(token: Long): Rational =
        IntArray(2).let { fields -> checked { nativePacketFilterTimeBase(token, fields) }; Rational(fields[0], fields[1]) }
    internal fun packetFilterDescribe(token: Long, stream: Long): Int = checked { nativePacketFilterDescribe(token, stream) }
    internal fun packetFilterFree(token: Long) = checked { nativePacketFilterFree(token) }
    internal fun codecCtxSetColor(context: Long, primaries: Int, transfer: Int, matrix: Int, range: Int, chromaLocation: Int) =
        checked { nativeCodecCtxSetColor(context, primaries, transfer, matrix, range, chromaLocation) }
    internal fun codecCtxSetSar(context: Long, sar: Rational) = checked { nativeCodecCtxSetSar(context, sar.num, sar.den) }
    internal fun codecCtxSetChannelLayout(context: Long, mask: Long) = checked { nativeCodecCtxSetChannelLayout(context, mask) }
    internal fun codecCtxChannelLayout(context: Long) = checked { nativeCodecCtxChannelLayout(context) }
    internal fun codecCtxAddMastering(context: Long, values: IntArray, flags: Int) = checked { nativeCodecCtxAddMastering(context, values, flags) }
    internal fun codecCtxAddLight(context: Long, maxCll: Int, maxFall: Int) = checked { nativeCodecCtxAddLight(context, maxCll, maxFall) }
    internal fun codecCtxGlobalHeader(context: Long) = checked { nativeCodecCtxGlobalHeader(context) }
    internal fun codecCtxPixelFormat(context: Long) = checked { nativeCodecCtxPixelFormat(context) }
    internal fun codecCtxWidth(context: Long) = checked { nativeCodecCtxWidth(context) }
    internal fun codecCtxHeight(context: Long) = checked { nativeCodecCtxHeight(context) }

    internal fun frameAlloc() = token("frame allocation") { nativeFrameAlloc() }
    internal fun frameFree(token: Long) = checked { nativeFrameFree(token) }
    internal fun framePts(token: Long) = checked { nativeFramePts(token) }
    internal fun frameWidth(token: Long) = checked { nativeFrameWidth(token) }
    internal fun frameHeight(token: Long) = checked { nativeFrameHeight(token) }
    internal fun frameFormat(token: Long) = checked { nativeFrameFormat(token) }
    internal fun frameIsKeyframe(token: Long) = checked { nativeFrameIsKeyframe(token) }
    internal fun frameFieldOrder(token: Long) = checked { nativeFrameFieldOrder(token) }
    internal fun frameView(token: Long): VideoView? = videoViewOf(checked { nativeFrameView(token) })
    internal fun frameIsDamaged(token: Long) = checked { nativeFrameIsDamaged(token) }
    internal fun frameCopyPlanes(token: Long) = checked { nativeFrameCopyPlanes(token) }
    internal fun framePlanesSize(token: Long) = checked { nativeFramePlanesSize(token) }
    internal fun frameCopyPlanesDirect(token: Long, destination: java.nio.ByteBuffer, position: Int) =
        checked { nativeFrameCopyPlanesDirect(token, destination, position) }
    internal fun frameSamplesToFloat(token: Long, channel: Int, destination: FloatArray, offset: Int, count: Int) =
        checked { nativeFrameSamplesToFloat(token, channel, destination, offset, count) }
    internal fun framePlaneLayout(token: Long): IntArray = checked { nativeFramePlaneLayout(token) } ?: IntArray(0)
    internal fun framePlaneBuffer(token: Long, plane: Int): java.nio.ByteBuffer? = checked { nativeFramePlaneBuffer(token, plane) }
    internal fun frameCopyPlanesInto(token: Long, destination: ByteArray) = checked { nativeFrameCopyPlanesInto(token, destination) }
    internal fun frameClosedCaptions(token: Long) = checked { nativeFrameClosedCaptions(token) }
    internal fun frameSideData(token: Long, type: Int, index: Int): ByteArray? = checked { nativeFrameSideData(token, type, index) }
    internal fun frameUnref(token: Long) = checked { nativeFrameUnref(token) }
    internal fun frameClone(token: Long) = token("frame clone") { nativeFrameClone(token) }
    internal fun frameConvertPixfmt(token: Long, format: Int) = token("frame conversion") { nativeFrameConvertPixfmt(token, format) }
    internal fun frameConvertDisplay(token: Long, format: Int, width: Int, height: Int) =
        token("frame conversion") { nativeFrameConvertDisplay(token, format, width, height) }
    internal fun frameConvertForEncoder(token: Long, context: Long) =
        token("frame conversion") { nativeFrameConvertForEncoder(token, context) }
    internal fun frameSuitsEncoder(token: Long, context: Long) = checked { nativeFrameSuitsEncoder(token, context) }
    internal fun frameEncodeImage(
        token: Long, codec: Long, maxWidth: Int, maxHeight: Int, quality: Int, square: Boolean, upright: Boolean,
    ) = checked { nativeFrameEncodeImage(token, codec, maxWidth, maxHeight, quality, square, upright) }
    internal fun frameDuration(token: Long) = checked { nativeFrameDuration(token) }
    internal fun frameSampleCount(token: Long) = checked { nativeFrameSampleCount(token) }
    internal fun frameSampleRate(token: Long) = checked { nativeFrameSampleRate(token) }
    internal fun frameChannels(token: Long) = checked { nativeFrameChannels(token) }
    internal fun frameChannelLayoutText(token: Long): String? = checked { nativeFrameChannelLayoutText(token) }
    internal fun frameChannelLayout(token: Long) = checked { nativeFrameChannelLayout(token) }
    internal fun frameHdr(token: Long): HdrMetadata? = hdrFromInts(checked { nativeFrameHdr(token) })
    internal fun frameColorRange(token: Long) = checked { nativeFrameColorRange(token) }
    internal fun frameColorSpace(token: Long) = checked { nativeFrameColorSpace(token) }
    internal fun frameColorPrimaries(token: Long) = checked { nativeFrameColorPrimaries(token) }
    internal fun frameColorTransfer(token: Long) = checked { nativeFrameColorTransfer(token) }
    internal fun frameChromaLocation(token: Long) = checked { nativeFrameChromaLocation(token) }
    internal fun frameAlphaMode(token: Long) = checked { nativeFrameAlphaMode(token) }
    internal fun frameMetadata(token: Long) = checked { nativeFrameMetadata(token) }
    internal fun frameSampleAspectRatio(token: Long) = unpackRational(checked { nativeFrameSampleAspectRatio(token) })
    internal fun frameIsHardware(token: Long) = checked { nativeFrameIsHardware(token) }
    internal fun frameCropLeft(token: Long) = checked { nativeFrameCropLeft(token) }
    internal fun frameCropTop(token: Long) = checked { nativeFrameCropTop(token) }
    internal fun frameHwDownload(source: Long, destination: Long) = checked { nativeFrameHwDownload(source, destination) }
    internal fun frameHwUpload(like: Long, source: Long, destination: Long) = checked { nativeFrameHwUpload(like, source, destination) }
    internal fun frameHwPool(destination: Long, type: String, device: String?, swFormat: Int, width: Int, height: Int) =
        checked { nativeFrameHwPool(destination, type, device?.forCArgument(), swFormat, width, height) }
    internal fun frameHdrMessage(token: Long, message: Int): ByteArray? = checked { nativeFrameHdrMessage(token, message) }

    /** 0 when the two cannot be joined. */
    internal fun frameApplyGainMap(token: Long, map: Long, numbers: ByteArray): Long = checked { nativeFrameApplyGainMap(token, map, numbers) }
    internal fun frameHdr10Plus(token: Long): Hdr10PlusMetadata? = checked { nativeFrameHdr10Plus(token) }?.let(::hdr10PlusMetadataOf)
    internal fun frameDolbyVision(token: Long): DolbyVisionMetadata? =
        checked { nativeFrameDoviMetadata(token) }?.let(::dolbyVisionMetadataOf)
    internal fun frameDolbyVisionRpu(token: Long): DolbyVisionRpu? = checked { nativeFrameDoviRpu(token) }?.let(::dolbyVisionRpuOf)
    internal fun frameDolbyVisionPrepare(source: Long, destination: Long) =
        checked { nativeFrameDoviComposePrepare(source, destination) }
    internal fun frameDolbyVisionRows(source: Long, destination: Long, rowStart: Int, rowEnd: Int) =
        checked { nativeFrameDoviComposeRows(source, destination, rowStart, rowEnd) }
    internal fun frameUseBestEffort(token: Long) = checked { nativeFrameUseBestEffort(token) }
    internal fun frameSetPts(token: Long, value: Long) = checked { nativeFrameSetPts(token, value) }
    internal fun frameSetDuration(token: Long, value: Long) = checked { nativeFrameSetDuration(token, value) }
    /** [values] are those of [encoderValues]. */
    internal fun frameSetColor(token: Long, values: IntArray): Int {
        val (primaries, transfer, matrix, range, chroma) = values
        return checked { nativeFrameSetColor(token, primaries, transfer, matrix, range, chroma) }
    }
    internal fun frameSetSar(token: Long, value: Rational): Int = checked { nativeFrameSetSar(token, value.num, value.den) }
    internal fun frameSetFormat(token: Long, value: Int) = checked { nativeFrameSetFormat(token, value) }
    internal fun frameSetWidth(token: Long, value: Int) = checked { nativeFrameSetWidth(token, value) }
    internal fun frameSetHeight(token: Long, value: Int) = checked { nativeFrameSetHeight(token, value) }
    internal fun frameSetSampleRate(token: Long, value: Int) = checked { nativeFrameSetSampleRate(token, value) }
    internal fun frameSetSampleCount(token: Long, value: Int) = checked { nativeFrameSetSampleCount(token, value) }
    internal fun frameSetChannels(token: Long, value: Int) = checked { nativeFrameSetChannels(token, value) }
    internal fun frameSetLayoutMask(token: Long, mask: Long): Int = checked { nativeFrameSetLayoutMask(token, mask) }
    internal fun frameGetBuffer(token: Long, align: Int) = checked { nativeFrameGetBuffer(token, align) }
    /** The bytes of the packed planes of a picture, or a negative error code. */
    internal fun frameVideoBytes(format: Int, width: Int, height: Int) = checked { nativeFrameVideoBytes(format, width, height) }
    internal fun frameFillVideo(token: Long, bytes: ByteArray) = checked { nativeFrameFillVideo(token, bytes) }
    internal fun frameFillAudio(token: Long, bytes: ByteArray) = checked { nativeFrameFillAudio(token, bytes) }

    internal fun graphBuildVideo(description: String, width: Int, height: Int, format: Int, timeBase: Rational, frameRate: Rational, sar: Rational, color: GraphColor) = checked { nativeGraphBuildVideo(description, width, height, format, timeBase.num, timeBase.den, frameRate.num, frameRate.den, sar.num, sar.den, color.matrix, color.range, color.chroma, color.alpha) }
    internal fun graphBuildVideoHw(description: String, like: Long, timeBase: Rational, frameRate: Rational) = checked { nativeGraphBuildVideoHw(description.forCArgument(), like, timeBase.num, timeBase.den, frameRate.num, frameRate.den) }
    internal fun graphBuildAudio(description: String?, rate: Int, format: Int, channels: Int, timeBase: Rational, outFormat: Int, outRate: Int, outChannels: Int, layout: String, outLayoutMask: Long) = checked { nativeGraphBuildAudio(description, rate, format, channels, timeBase.num, timeBase.den, outFormat, outRate, outChannels, layout.forCArgument(), outLayoutMask) }
    internal fun graphBuildVideoMulti(description: String, count: Int, widths: IntArray, heights: IntArray, formats: IntArray, tbns: IntArray, tbds: IntArray, frns: IntArray, frds: IntArray, sarns: IntArray, sards: IntArray, spaces: IntArray, ranges: IntArray, chromas: IntArray, alphas: IntArray) = checked { nativeGraphBuildVideoMulti(description, count, widths, heights, formats, tbns, tbds, frns, frds, sarns, sards, spaces, ranges, chromas, alphas) }
    internal fun graphBuildAudioMulti(description: String?, count: Int, rates: IntArray, formats: IntArray, channels: IntArray, tbns: IntArray, tbds: IntArray, outFormat: Int, outRate: Int, outChannels: Int, layouts: String, outLayoutMask: Long) = checked { nativeGraphBuildAudioMulti(description, count, rates, formats, channels, tbns, tbds, outFormat, outRate, outChannels, layouts.forCArgument(), outLayoutMask) }
    internal fun graphFree(token: Long) = checked { nativeGraphFree(token) }
    internal fun graphSend(source: Long, frame: Long) = checked { nativeGraphSend(source, frame) }
    internal fun graphReceive(sink: Long, frame: Long) = checked { nativeGraphReceive(sink, frame) }
    internal fun graphFailedRequests(source: Long) = checked { nativeGraphFailedRequests(source) }
    internal fun graphSetFrameSize(sink: Long, size: Int) = checked { nativeGraphSetFrameSize(sink, size) }
    internal fun graphTimeBase(sink: Long) = unpackRational(checked { nativeGraphTimeBase(sink) })
    internal fun graphFrameRate(sink: Long) = unpackRational(checked { nativeGraphFrameRate(sink) })

    private inline fun <T> checked(block: () -> T): T = try {
        requireCompatible()
        block()
    } catch (error: JniNativeException) {
        throw error.asFFmpegException()
    } catch (error: JniHandleException) {
        throw FFmpegException(FFmpegError.Internal(error.message ?: "invalid native handle"))
    }

    private inline fun token(label: String, block: () -> Long): Long = checked {
        block().also { if (it == 0L) throw FFmpegException(FFmpegError.Internal("$label returned no native handle")) }
    }

    /** More than the pixel formats that FFmpeg has. A format above it is read again each time. */
    private const val FORMAT_NAMES = 512

    internal const val KIND_CODEC_PAR = 3
    internal const val KIND_DICT = 4
    internal const val KIND_DICT_ENTRY = 5
    internal const val KIND_STREAM = 11
    private const val JVM_OK = 0
    private const val JVM_UNSUPPORTED = -2
}

private fun Array<String>.forCArguments(): Array<String> = Array(size) { this[it].forCArgument() }

internal class JniHandleException(message: String?) : RuntimeException(message)
internal class JniNativeException(message: String?) : RuntimeException(message)

private fun JniNativeException.asFFmpegException(): FFmpegException {
    val fields = (message ?: "").split('|', limit = 3)
    val code = fields.firstOrNull()?.toIntOrNull() ?: 0
    val context = fields.getOrNull(1).orEmpty()
    val detail = fields.getOrNull(2).orEmpty().ifEmpty { "AVERROR($code)" }
    val text = if (context.isEmpty()) "$detail (code=$code)" else "$context: $detail (code=$code)"
    return FFmpegException(FFmpegError.fromCode(code, text))
}

internal fun parseIdentity(serialized: String): FFmpegIdentity {
    val fields = serialized.split('\u001f')
    if (fields.size != 31) throw FFmpegException(FFmpegError.Internal("Malformed JNI identity report: expected 31 fields, got ${fields.size}"))
    fun triple(value: String): IntArray = value.split('.').map { it.toInt() }.let {
        if (it.size != 3) throw NumberFormatException(value)
        intArrayOf(it[0], it[1], it[2])
    }
    val names = listOf("libavutil", "libavcodec", "libavformat", "libavfilter", "libswscale", "libswresample")
    val verdicts = listOf("ok", "major mismatch", "runtime older than headers", "micro older than headers", "configuration disagrees")
    return try {
        val libraries = (0 until 6).map { index ->
            val base = 4 + index * 3
            val header = triple(fields[base])
            val runtime = triple(fields[base + 1])
            FFmpegLibraryIdentity(names[index], header[0], header[1], header[2], runtime[0], runtime[1], runtime[2], LibraryCompatibility.ofText(verdicts.getOrElse(fields[base + 2].toInt()) { "" }))
        }
        FFmpegIdentity(
            status = fields[0].toInt(), bypassed = fields[1].toInt() != 0,
            bypassedStatus = fields[1].toInt(), cAbiVersion = "${fields[2]}.${fields[3]}",
            libraries = libraries, configurationsAgree = fields[22].toInt() != 0,
            configurationsDisagreed = fields[24].takeIf { it.isNotEmpty() }?.split(", ") ?: emptyList(),
            buildFFmpegRef = fields[25], buildLicenseFlavour = fields[26],
            buildProvisioningDir = fields[27], runtimeVersionInfo = fields[28],
            runtimeLicense = fields[29], provisioning = fields[30],
        )
    } catch (error: RuntimeException) {
        throw FFmpegException(FFmpegError.Internal("Malformed JNI identity report: ${error.message}"))
    }
}

internal fun unpackRational(value: Long): Rational {
    val denominator = value.toInt()
    return Rational((value ushr 32).toInt(), if (denominator == 0) 1 else denominator)
}
internal actual object FFErrors {
    actual val EAGAIN: Int get() = Internals.errorEagain
    actual val EOF: Int get() = Internals.errorEof
}

internal actual fun avError(code: Int): FFmpegError = FFmpegError.fromCode(code, "${Internals.strerror(code)} (code=$code)")
internal fun pixelFormatFromAv(value: Int): PixelFormat = if (value < 0) PixelFormat.None else Internals.pixelFormatName(value)?.let(::PixelFormat) ?: PixelFormat.None
internal fun pixelFormatToAv(format: PixelFormat): Int = Internals.pixelFormatValue(format.name)
internal fun sampleFormatFromAv(value: Int): SampleFormat = if (value < 0) SampleFormat.None else Internals.sampleFormatName(value)?.let(::SampleFormat) ?: SampleFormat.None
internal fun sampleFormatToAv(format: SampleFormat): Int = Internals.sampleFormatValue(format.name)
internal actual fun rescaleQ(value: Long, source: Rational, destination: Rational): Long = Internals.rescaleQ(value, source, destination)

/** Leaf actual performs only the platform-specific load. [Internals.identity] then runs the gate,
 * maps its report and attaches in that order exactly once. */
internal expect object JniLibrary {
    val isAndroid: Boolean
    fun ensureLoaded()
}

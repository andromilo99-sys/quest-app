put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Quest")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Cannot create gallery entry")
        resolver.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        file.delete()
        return uri
    }

    private suspend fun transform(
        mode: Mode,
        video: Uri,
        audio: Uri?,
        muteOriginal: Boolean,
        out: File,
        onProgress: (Float) -> Unit,
    ) = suspendCancellableCoroutine<Unit> { cont ->
        val builder = Transformer.Builder(context)
        if (mode == Mode.ANTILAG) builder.setVideoMimeType(MimeTypes.VIDEO_H265)

        var poller: Job? = null
        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                poller?.cancel()
                if (cont.isActive) cont.resume(Unit)
            }

            override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exportException: ExportException,
            ) {
                poller?.cancel()
                if (cont.isActive) cont.resumeWithException(exportException)
            }
        }
        val transformer = builder.addListener(listener).build()

        poller = CoroutineScope(Dispatchers.Main).launch {
            val holder = ProgressHolder()
            while (true) {
                if (transformer.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) {
                    onProgress(holder.progress / 100f)
                }
                delay(300)
            }
        }
        c

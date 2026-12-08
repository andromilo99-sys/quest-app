if (audio != null) {
            val end = minOf(durationMs(audio), durationMs(video))
            val clip = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(0)
                .setEndPositionMs(end)
                .build()
            val audioItem = EditedMediaItem.Builder(
                MediaItem.Builder().setUri(audio).setClippingConfiguration(clip).build()
            ).setRemoveVideo(true).build()
            sequences += EditedMediaItemSequence.Builder(audioItem).build()
        }
        return Composition.Builder(sequences).build()
    }

    private fun durationMs(uri: Uri): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: Long.MAX_VALUE
        } finally {
            r.release()
        }
    }
}

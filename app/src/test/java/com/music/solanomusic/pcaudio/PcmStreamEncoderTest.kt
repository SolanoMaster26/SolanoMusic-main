// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import com.music.solanomusic.playback.audio.AudioBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class PcmStreamEncoderTest {
    @Test fun convertsPostDspStereoToLittleEndianPcm16() {
        val block = AudioBlock(channelCount = 2, capacityFrames = 4).apply {
            samples[0] = -1f; samples[1] = 1f
            samples[2] = 0f; samples[3] = 0f
            samples[4] = 0.5f; samples[5] = -0.5f
            samples[6] = 0.25f; samples[7] = -0.25f
            setFrameCount(4)
        }
        val bytes = PcmStreamEncoder().encode(block, 48_000)
        assertNotNull(bytes)
        assertEquals(12, bytes!!.size) // first frame seeds the interpolator
        assertEquals(0, bytes[0].toInt())
        assertEquals(0, bytes[1].toInt())
        assertEquals(0, bytes[2].toInt())
        assertEquals(0, bytes[3].toInt())
    }

    @Test fun resamplesMonoToStereoAt48Khz() {
        val block = AudioBlock(channelCount = 1, capacityFrames = 5).apply {
            for (i in 0 until 5) samples[i] = 0.25f
            setFrameCount(5)
        }
        val bytes = PcmStreamEncoder().encode(block, 44_100)
        assertNotNull(bytes)
        assertEquals(16, bytes!!.size) // four stereo frames after resampling
        for (i in bytes.indices step 4) {
            assertEquals(bytes[i].toInt(), bytes[i + 2].toInt())
            assertEquals(bytes[i + 1].toInt(), bytes[i + 3].toInt())
        }
    }
}

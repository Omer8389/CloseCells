package com.closecells.app;

import android.content.Context;
import android.net.Uri;

import androidx.media3.common.Effect;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.SonicAudioProcessor;
import androidx.media3.effect.Brightness;
import androidx.media3.effect.Contrast;
import androidx.media3.effect.HslAdjustment;
import androidx.media3.effect.OverlayEffect;
import androidx.media3.effect.Presentation;
import androidx.media3.effect.RgbAdjustment;
import androidx.media3.effect.SpeedChangeEffect;
import androidx.media3.effect.ScaleAndRotateTransformation;
import androidx.media3.transformer.DefaultEncoderFactory;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.Transformer;
import androidx.media3.transformer.VideoEncoderSettings;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@UnstableApi
final class VideoEdits {
    static List<Effect> effects(MediaEdits edits, CameraMedia.VideoInfo input, boolean export) {
        List<Effect> video = new ArrayList<>();
        if (edits.rotation != 0) {
            video.add(new ScaleAndRotateTransformation.Builder().setRotationDegrees(-edits.rotation).build());
        }
        if (edits.frame.aspect > 0) {
            video.add(Presentation.createForAspectRatio(edits.frame.aspect, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP));
        }
        float amount = edits.filterStrength / 100f;
        float tone = switch (edits.tone) {
            case WARM -> amount;
            case COOL -> -amount;
            default -> 0;
        };
        float temperature = edits.warmth / 100f + tone;
        if (temperature != 0) {
            video.add(new RgbAdjustment.Builder().setRedScale(1 + .13f * temperature)
                    .setBlueScale(1 - .13f * temperature).build());
        }
        float saturation = edits.saturation;
        if (edits.tone == MediaEdits.Tone.MONO) saturation = (saturation + 100) * (1 - amount) - 100;
        if (saturation != 0) video.add(new HslAdjustment.Builder().adjustSaturation(saturation).build());
        if (edits.brightness != 0) video.add(new Brightness(edits.brightness / 200f));
        if (edits.contrast != 0) video.add(new Contrast(edits.contrast / 125f));
        MediaEdits.Crop dimensions = MediaEdits.crop(input.width(), input.height(), edits.rotation, edits.frame);
        if (export && edits.compact && dimensions.height() > 720) {
            video.add(Presentation.createForHeight(720));
        }
        if (export && !edits.caption.isEmpty()) {
            CaptionTrack caption = edits.captionTrack();
            CaptionTrack.Range interval = caption.exportRange(edits.startMs, edits.endMs);
            if (!interval.empty()) {
                // Clipped frames start at zero. Apply the overlay before the speed effect retimes them.
                video.add(new OverlayEffect(Collections.singletonList(new VideoCaption(caption, interval))));
            }
        }
        if (export && edits.speed != 1) video.add(new SpeedChangeEffect(edits.speed));
        return video;
    }

    static MediaItem preview(File source) {
        return new MediaItem.Builder().setUri(Uri.fromFile(source)).build();
    }

    static EditedMediaItem export(File source, MediaEdits edits, CameraMedia.VideoInfo input) {
        MediaItem.Builder media = preview(source).buildUpon();
        if (edits.clipped(input.duration())) {
            media.setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(edits.startMs).setEndPositionMs(edits.endMs).build());
        }
        List<AudioProcessor> audio = Collections.emptyList();
        if (!edits.mute && edits.speed != 1) {
            SonicAudioProcessor speed = new SonicAudioProcessor();
            speed.setSpeed(edits.speed);
            audio = Collections.singletonList(speed);
        }
        return new EditedMediaItem.Builder(media.build())
                .setRemoveAudio(edits.mute)
                .setEffects(new Effects(audio, effects(edits, input, true)))
                .build();
    }

    static Transformer create(Context context, boolean compact, Transformer.Listener listener) {
        Transformer.Builder builder = new Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(listener);
        if (compact) {
            VideoEncoderSettings settings = new VideoEncoderSettings.Builder().setBitrate(1_600_000).build();
            builder.setEncoderFactory(new DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(settings).build());
        }
        return builder.build();
    }
}

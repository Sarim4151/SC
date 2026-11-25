"""
Optional script to train a fast 13-class MobileNetV3-Small chess piece classifier
and export it to LiteRT (.tflite) for arbitrary mid-game board scanning.

Usage:
  1. Prepare dataset folders: dataset/train/{empty,wP,wN,wB,wR,wQ,wK,bP,bN,bB,bR,bQ,bK}
  2. Run: python train_piece_classifier.py
  3. Copy chess_pieces.tflite into app/src/main/assets/chess_pieces.tflite
"""

import tensorflow as tf

IMG_SIZE = 64
NUM_CLASSES = 13
CLASS_NAMES = ["empty", "wP", "wN", "wB", "wR", "wQ", "wK", "bP", "bN", "bB", "bR", "bQ", "bK"]


def build_model():
    base = tf.keras.applications.MobileNetV3Small(
        input_shape=(IMG_SIZE, IMG_SIZE, 3),
        include_top=False,
        weights="imagenet",
        minimalistic=True,
    )
    x = tf.keras.layers.GlobalAveragePooling2D()(base.output)
    x = tf.keras.layers.Dropout(0.2)(x)
    outputs = tf.keras.layers.Dense(NUM_CLASSES, activation="softmax")(x)
    model = tf.keras.Model(inputs=base.input, outputs=outputs)
    model.compile(
        optimizer=tf.keras.optimizers.Adam(1e-3),
        loss="sparse_categorical_crossentropy",
        metrics=["accuracy"],
    )
    return model


def export_tflite(model, out_path="chess_pieces.tflite"):
    converter = tf.lite.TFLiteConverter.from_keras_model(model)
    converter.optimizations = [tf.lite.Optimize.DEFAULT]
    tflite_model = converter.convert()
    with open(out_path, "wb") as f:
        f.write(tflite_model)
    print(f"Exported quantized LiteRT model to {out_path}")


if __name__ == "__main__":
    train_ds = tf.keras.utils.image_dataset_from_directory(
        "dataset/train",
        class_names=CLASS_NAMES,
        image_size=(IMG_SIZE, IMG_SIZE),
        batch_size=64,
    ).map(lambda x, y: (x / 255.0, y))

    model = build_model()
    model.fit(train_ds, epochs=12)
    export_tflite(model)

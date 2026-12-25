// A profile photo chosen in ARVIO Web: cropped to a centred square, scaled down
// and saved as a JPEG, in the same form the Android app stores in the account
// (base64 JPEG in profileAvatarImagesById, keyed by profile id).

/** Pixel size of a saved profile photo. Profile tiles are shown at up to ~180 CSS px. */
export const PROFILE_PHOTO_SIZE = 384;
/** Larger files are refused before decoding them. */
export const PROFILE_PHOTO_MAX_BYTES = 25 * 1024 * 1024;
const JPEG_QUALITY = 0.86;

/** The largest centred square of a width × height image. */
export function centredSquare(width: number, height: number) {
  const side = Math.max(0, Math.min(width, height));
  return { x: Math.floor((width - side) / 2), y: Math.floor((height - side) / 2), side };
}

/** Base64 without its data-URL prefix: the form Android writes and reads. */
export function base64FromDataUrl(dataUrl: string) {
  const comma = dataUrl.indexOf(",");
  return comma >= 0 && dataUrl.slice(0, comma).endsWith(";base64") ? dataUrl.slice(comma + 1) : "";
}

/** A new avatarImageVersion: changes whenever the photo does, so other devices reload it. */
export function nextPhotoVersion(previous: number | null | undefined, now = Date.now()) {
  return Math.max(now, (Number(previous) || 0) + 1);
}

async function decode(file: Blob): Promise<CanvasImageSource & { width: number; height: number; close?: () => void }> {
  if (typeof createImageBitmap === "function") {
    try { return await createImageBitmap(file, { imageOrientation: "from-image" }); }
    catch { /* fall back to <img>, which some browsers decode more formats with */ }
  }
  const url = URL.createObjectURL(file);
  try {
    const image = new Image();
    image.decoding = "async";
    image.src = url;
    await image.decode();
    return Object.assign(image, { width: image.naturalWidth, height: image.naturalHeight });
  } finally {
    URL.revokeObjectURL(url);
  }
}

/** Turn a chosen image file into the base64 JPEG saved for the profile. */
export async function profilePhotoFromFile(file: Blob): Promise<string> {
  if (file.type && !file.type.startsWith("image/")) throw new Error("Choose an image file.");
  if (file.size > PROFILE_PHOTO_MAX_BYTES) throw new Error("That image is too large. Choose one under 25 MB.");
  let source: Awaited<ReturnType<typeof decode>>;
  try { source = await decode(file); }
  catch { throw new Error("This browser can't open that image. Try a JPEG or PNG."); }
  try {
    const { x, y, side } = centredSquare(source.width, source.height);
    if (!side) throw new Error("That image is empty.");
    const size = Math.min(PROFILE_PHOTO_SIZE, side);
    const canvas = document.createElement("canvas");
    canvas.width = size;
    canvas.height = size;
    const context = canvas.getContext("2d");
    if (!context) throw new Error("This browser can't prepare the photo.");
    // JPEG has no transparency: put transparent PNGs on the app's dark background.
    context.fillStyle = "#141414";
    context.fillRect(0, 0, size, size);
    context.imageSmoothingQuality = "high";
    context.drawImage(source, x, y, side, side, 0, 0, size, size);
    const base64 = base64FromDataUrl(canvas.toDataURL("image/jpeg", JPEG_QUALITY));
    if (!base64) throw new Error("This browser can't prepare the photo.");
    return base64;
  } finally {
    source.close?.();
  }
}

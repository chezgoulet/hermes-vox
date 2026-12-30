// JNI bridge from Piper TTS to espeak-ng's phonemizer.
//
// sherpa-onnx 2.x keeps the VITS (Piper) model path but no longer links
// espeak-ng; it expects pre-phonemized Unicode codepoints through
// GenerationConfig.phonemeCodepoints. This small side-by-side library supplies
// those phonemes from the GPL-3.0 espeak-ng fork used by Piper, so the app can
// run Piper voices beside the Apache-2.0 sherpa-onnx 2.0.4 runtime.
//
// The phonemization logic (sentence splitting, clause terminators, language
// flags) comes from the upstream piper-phonemize sources pinned by the build
// script. The espeak-ng data directory comes from the downloaded Piper model
// archive (espeak-ng-data/).

#include <jni.h>

#include <mutex>
#include <string>
#include <vector>

#include <espeak-ng/speak_lib.h>

#include "phonemize.hpp"

namespace {

std::mutex g_mutex;
bool g_initialized = false;
std::string g_data_dir;

std::string ToUtf8(char32_t cp) {
  std::string out;
  if (cp <= 0x7F) {
    out += static_cast<char>(cp);
  } else if (cp <= 0x7FF) {
    out += static_cast<char>(0xC0 | ((cp >> 6) & 0x1F));
    out += static_cast<char>(0x80 | (cp & 0x3F));
  } else if (cp <= 0xFFFF) {
    out += static_cast<char>(0xE0 | ((cp >> 12) & 0x0F));
    out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
    out += static_cast<char>(0x80 | (cp & 0x3F));
  } else if (cp <= 0x10FFFF) {
    out += static_cast<char>(0xF0 | ((cp >> 18) & 0x07));
    out += static_cast<char>(0x80 | ((cp >> 12) & 0x3F));
    out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
    out += static_cast<char>(0x80 | (cp & 0x3F));
  }
  return out;
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hermesvox_PiperPhonemizer_nativeInit(JNIEnv *env, jobject /*thiz*/, jstring data_dir) {
  if (data_dir == nullptr) return JNI_FALSE;
  const char *chars = env->GetStringUTFChars(data_dir, nullptr);
  if (chars == nullptr) return JNI_FALSE;
  std::string dir(chars);
  env->ReleaseStringUTFChars(data_dir, chars);
  if (dir.empty()) return JNI_FALSE;

  std::lock_guard<std::mutex> lock(g_mutex);
  if (g_initialized) return JNI_TRUE;
  // The model archive carries the complete espeak-ng-data directory, with the
  // dictionaries for every language the app offers. Initialise once per
  // process; subsequent voice switches reuse the same engine.
  int rate = espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, dir.c_str(), 0);
  if (rate <= 0) return JNI_FALSE;
  g_initialized = true;
  g_data_dir = dir;
  return JNI_TRUE;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_hermesvox_PiperPhonemizer_nativePhonemize(JNIEnv *env, jobject /*thiz*/, jstring text,
                                                   jstring voice) {
  if (text == nullptr || voice == nullptr) return nullptr;
  const char *text_chars = env->GetStringUTFChars(text, nullptr);
  if (text_chars == nullptr) return nullptr;
  std::string in_text(text_chars);
  env->ReleaseStringUTFChars(text, text_chars);

  const char *voice_chars = env->GetStringUTFChars(voice, nullptr);
  if (voice_chars == nullptr) return nullptr;
  std::string in_voice(voice_chars);
  env->ReleaseStringUTFChars(voice, voice_chars);

  std::vector<std::vector<piper::Phoneme>> sentences;
  {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_initialized) return nullptr;
    piper::eSpeakPhonemeConfig config;
    config.voice = in_voice;
    try {
      piper::phonemize_eSpeak(in_text, config, sentences);
    } catch (...) {
      return nullptr;
    }
  }
  if (sentences.empty()) return nullptr;

  jclass string_class = env->FindClass("java/lang/String");
  if (string_class == nullptr) return nullptr;
  jobjectArray out = env->NewObjectArray(static_cast<jsize>(sentences.size()), string_class, nullptr);
  if (out == nullptr) return nullptr;

  for (size_t i = 0; i < sentences.size(); ++i) {
    std::string utf8;
    utf8.reserve(sentences[i].size() * 3);
    for (char32_t cp : sentences[i]) utf8 += ToUtf8(cp);
    jstring sentence = env->NewStringUTF(utf8.c_str());
    if (sentence == nullptr) return nullptr;
    env->SetObjectArrayElement(out, static_cast<jsize>(i), sentence);
    env->DeleteLocalRef(sentence);
  }
  return out;
}

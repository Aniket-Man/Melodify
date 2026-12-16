#include <jni.h>
#include <memory>
#include <string>
#include <vector>
#include "sentencepiece_processor.h"
namespace {
using Processor=sentencepiece::SentencePieceProcessor;
std::string bytes(JNIEnv* e,jbyteArray a){
  auto n=e->GetArrayLength(a); std::string s(n,'\0');
  if(n)e->GetByteArrayRegion(a,0,n,reinterpret_cast<jbyte*>(s.data())); return s;
}
jbyteArray array(JNIEnv* e,const std::string& s){
  auto n=static_cast<jsize>(s.size()); auto a=e->NewByteArray(n);
  if(a&&n)e->SetByteArrayRegion(a,0,n,reinterpret_cast<const jbyte*>(s.data()));return a;
}
void error(JNIEnv* e,const char* msg){
  if(!e->ExceptionCheck()){ auto c=e->FindClass("java/io/IOException");if(c)e->ThrowNew(c,msg);}
}
}
extern "C" JNIEXPORT jlong JNICALL Java_com_aniket_melodify_app_data_audiobook_engine_NativeSentencePiece_open(JNIEnv* e,jclass,jbyteArray path){
 try{
  auto filename=bytes(e,path);auto p=std::make_unique<Processor>();
  if(e->ExceptionCheck()||!p->Load(filename).ok()){error(e,"Cannot open SentencePiece model");return 0;}
  return reinterpret_cast<jlong>(p.release());
 }catch(...){error(e,"Cannot initialize tokenizer");return 0;}
}
extern "C" JNIEXPORT jobjectArray JNICALL Java_com_aniket_melodify_app_data_audiobook_engine_NativeSentencePiece_pieces(JNIEnv* e,jclass,jlong h,jbyteArray input){
 try{
  auto s=bytes(e,input);std::vector<std::string> out;
  if(e->ExceptionCheck()||!reinterpret_cast<Processor*>(h)->Encode(s,&out).ok()){error(e,"Cannot tokenize text");return nullptr;}
  auto c=e->FindClass("[B");if(!c)return nullptr;auto a=e->NewObjectArray(out.size(),c,nullptr);if(!a)return nullptr;
  for(jsize i=0;i<static_cast<jsize>(out.size());++i){
    auto v=array(e,out[i]);if(!v||e->ExceptionCheck())return nullptr;
    e->SetObjectArrayElement(a,i,v);e->DeleteLocalRef(v);if(e->ExceptionCheck())return nullptr;
  }return a;
 }catch(...){error(e,"Cannot tokenize text");return nullptr;}
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_com_aniket_melodify_app_data_audiobook_engine_NativeSentencePiece_join(JNIEnv* e,jclass,jlong h,jobjectArray input){
 try{
  std::vector<std::string> p;
  for(jsize i=0,n=e->GetArrayLength(input);i<n;++i){
    auto a=static_cast<jbyteArray>(e->GetObjectArrayElement(input,i));if(!a||e->ExceptionCheck())return nullptr;
    p.push_back(bytes(e,a));e->DeleteLocalRef(a);if(e->ExceptionCheck())return nullptr;
  }
  std::string out;if(!reinterpret_cast<Processor*>(h)->Decode(p,&out).ok()){error(e,"Cannot decode pieces");return nullptr;}
  return array(e,out);
 }catch(...){error(e,"Cannot decode pieces");return nullptr;}
}
extern "C" JNIEXPORT void JNICALL Java_com_aniket_melodify_app_data_audiobook_engine_NativeSentencePiece_dispose(JNIEnv*,jclass,jlong h){
 delete reinterpret_cast<Processor*>(h);
}

extern "C" JNIEXPORT jintArray JNICALL Java_com_aniket_melodify_app_data_audiobook_engine_NativeSentencePiece_tokenIds(JNIEnv* e,jclass,jlong h,jbyteArray input){
 try {
  auto s=bytes(e,input); std::vector<int> ids;
  if(e->ExceptionCheck() || !reinterpret_cast<Processor*>(h)->Encode(s,&ids).ok()){
    error(e,"Cannot tokenize text to IDs"); return nullptr;
  }
  auto a=e->NewIntArray(static_cast<jsize>(ids.size())); if(!a)return nullptr;
  std::vector<jint> out(ids.begin(),ids.end());
  if(!out.empty())e->SetIntArrayRegion(a,0,static_cast<jsize>(out.size()),out.data());
  return a;
 } catch(...) { error(e,"Cannot tokenize text to IDs");return nullptr; }
}

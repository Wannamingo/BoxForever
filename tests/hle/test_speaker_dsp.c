#include "native/dev/apu/speaker_dsp.h"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>

int main(void)
{
    BfDsp d = {0};
    int16_t pcm[1024], original[1024];
    for (int i=0;i<1024;i++) original[i]=pcm[i]=(int16_t)(i*127);
    bf_mix(&d,bf_sound(0,0,0,0,0),pcm,512,100);
    assert(!memcmp(pcm,original,sizeof(pcm)));
    bf_mix(&d,bf_sound(0,0,0,0,8),pcm,512,50);
    for(int i=0;i<1024;i++) assert(pcm[i]==original[i]/2);
    pcm[0]=1000; pcm[1]=-1000;
    bf_mix(&d,bf_sound(12,0,0,0,0),pcm,1,100);
    assert(abs(pcm[0]-3981)<=1 && pcm[0]==-pcm[1]);
    printf("+12 dB: 1000 -> %d\n",pcm[0]);
    pcm[0]=32767; pcm[1]=-32768;
    bf_mix(&d,bf_sound(12,12,12,12,1),pcm,1,100);
    assert(pcm[0]>30000 && pcm[1]<-30000);
    bf_mix(&d,bf_sound(12,12,12,12,1),pcm,1,0);
    assert(!pcm[0] && !pcm[1]);
    for (int flags=0;flags<16;flags++) {
        memcpy(pcm,original,sizeof(pcm));
        bf_mix(&d,bf_sound(6,-6,3,-2,flags),pcm,512,100);
        for(int i=0;i<512;i++) if (flags & 4) assert(pcm[2*i]==pcm[2*i+1]);
    }
    int16_t ring[32];
    for(int i=0;i<16;i++){ring[i*2]=(int16_t)(i*100);ring[i*2+1]=-ring[i*2];}
    unsigned take=100;
    d=(BfDsp){0};
    assert(bf_resample(&d,ring,16,14,12,12,pcm,8,&take)==8 && take==8);
    assert(pcm[0]==1400 && pcm[2]==1500 && pcm[4]==0 && pcm[5]==0);
    assert(bf_resample(&d,ring,16,0,0,10,pcm,512,&take)==0 && !take);
    for(int i=0;i<10000;i++){
        unsigned available=(unsigned)(i%17), requested=(unsigned)(i%29);
        unsigned got=bf_resample(&d,ring,16,(unsigned)i%16,available,8,pcm,requested,&take);
        assert(got<=requested && take<=available && abs(d.ppm)<=5000 && d.phase<1000000);
        for(unsigned j=0;j<got;j++) assert(pcm[2*j]==-pcm[2*j+1]);
    }
    int16_t *big=calloc(8192,sizeof(int16_t));
    assert(big);
    d=(BfDsp){0};
    for(int i=0;i<100;i++) bf_resample(&d,big,4096,0,4096,1024,pcm,512,&take);
    assert(d.ppm==5000 && take>=514 && take<=515);
    for(int i=0;i<100;i++) bf_resample(&d,big,4096,0,600,2048,pcm,512,&take);
    assert(d.ppm==-5000 && take>=509 && take<=510);
    free(big);
    puts("PASS stereo bypass, gain, mute, limiter, mono, ring wrap, starvation, drift limits");
    return 0;
}

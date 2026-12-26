#include "scenario.h"
#include <stdio.h>
#include <stdlib.h>

static void line(void *context, const char *text) { (void)context; puts(text); }

int main(int argc, char **argv) {
    int failed=argc<2;
    if(failed) fputs("usage: openfyt-scenario FILE...\n",stderr);
    for(int i=1;i<argc;++i) {
        static char text[65536];
        FILE *file=fopen(argv[i],"rb");
        size_t n=file ? fread(text,1,sizeof text-1,file) : 0;
        if(!file || ferror(file) || !feof(file)) { fprintf(stderr,"%s: cannot read, or too long\n",argv[i]); if(file) fclose(file); return 2; }
        fclose(file); text[n]=0;
        if(argc>2) printf("== %s\n",argv[i]);
        failed|=!scenario_run(text,line,0);
    }
    return failed;
}

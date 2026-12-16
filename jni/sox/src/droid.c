#include "sox_i.h"
#include <limits.h>

typedef struct {
	size_t buffer_size;
	float *buf;
} priv_t;

extern int pushSoxFloat(const float *buf, int samples);
extern void soxOverDone();
static int startwrite(sox_format_t *ft)
{
	priv_t * p = (priv_t *)ft->priv;
	p->buffer_size = sox_globals.bufsiz;
	p->buf = lsx_malloc(p->buffer_size * sizeof(*p->buf));

	if (ft->signal.channels == 0) {
		ft->signal.channels = 2;
	}
	if (ft->signal.rate <= 0) {
		ft->signal.rate = 44100;
	}
	ft->encoding.bits_per_sample = 32;
	ft->encoding.encoding = SOX_ENCODING_SIGN2;
	return SOX_SUCCESS;
}

static size_t write_samples(sox_format_t *ft, const sox_sample_t *buf, size_t nsamp)
{
	priv_t * p = (priv_t *)ft->priv;
	if (nsamp > INT_MAX || nsamp > SIZE_MAX / sizeof(*p->buf)) return 0;
	if (nsamp > p->buffer_size) {
		float *grown = realloc(p->buf, nsamp * sizeof(*p->buf));
		if (grown == NULL) {
			return 0;
		}
		p->buf = grown;
		p->buffer_size = nsamp;
	}
	/* Preserve low-level detail from SoX's signed 32-bit mix through AudioTrack. */
	for (size_t i = 0; i < nsamp; i++)
		p->buf[i] = (float)buf[i] * (1.0f / 2147483648.0f);
	return pushSoxFloat(p->buf, (int)nsamp) ? nsamp : 0;
}

static int stopwrite(sox_format_t *ft)
{
	free(((priv_t*)ft->priv)->buf);
	soxOverDone();
	return SOX_SUCCESS;
}

static int startread(sox_format_t *ft)
{
	return SOX_EOF;
}

static size_t read_samples(sox_format_t *ft, sox_sample_t *buf, size_t nsamp)
{
	return SOX_EOF;
}
static int stopread(sox_format_t *ft)
{
	return SOX_EOF;
}
LSX_FORMAT_HANDLER(droid)
{
	static char const *const names[] = { "droid", NULL };
	static unsigned const write_encodings[] = {
		SOX_ENCODING_SIGN2, 32, 0, 0
	};
	static sox_format_handler_t const handler = {SOX_LIB_VERSION_CODE,
		"Android AudioTrack client",
		names, SOX_FILE_DEVICE | SOX_FILE_NOSTDIO,
		startread, read_samples, stopread,
		startwrite, write_samples, stopwrite,
		NULL, write_encodings, NULL, sizeof(priv_t)
	};
	return &handler;
}

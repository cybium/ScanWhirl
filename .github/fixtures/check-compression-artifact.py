"""Validate only the synthetic compression fixture's emitted contents. python check-compression-artifact.py DIR"""
from pathlib import Path
import json,hashlib,sys,io
import fitz
from pypdf import PdfReader
from PIL import Image,ImageStat
root=Path(sys.argv[1]); m=json.loads((root/'manifest.json').read_text(encoding='utf-8-sig'))
assert m['fixtureVersion']==1 and m['scope']=='invented synthetic test, real Android JPEG/PDF'
def h(b):return hashlib.sha256(b).hexdigest()
def check(p,row):
    b=p.read_bytes(); assert h(b)==row['sha256'] and len(b)==row['bytes']
    return b
out={}
for key in ['source','hit','nearMiss','impossible','retry']:
    row=m[key]; p=root/(key+'.pdf');assert row['pdf']==p.name
    b=check(p,row);r=PdfReader(io.BytesIO(b),strict=True);assert not r.is_encrypted and len(r.pages)==1
    dims=[float(r.pages[0].mediabox.width),float(r.pages[0].mediabox.height)]
    with fitz.open(stream=b,filetype='pdf') as d:
        assert len(d)==1; pg=d[0]
        assert [pg.rect.width,pg.rect.height]==dims
        if key=='source':same=dims
        else:assert dims==same,'physical paper geometry changed'
        pix=pg.get_pixmap(alpha=False);pix.save(str(root/(key+'.png')))
        ims=pg.get_images(full=True);assert len(ims)==1
        raw=d.extract_image(ims[0][0])['image']
        assert h(raw)==row['JPEG_SHA256'] and len(raw)==row['jpegBytes']
        with Image.open(io.BytesIO(raw)) as im:
            im.load();assert im.size==(720,1000) and im.format=='JPEG'
            # General content sanity; this is not a human/OCR readability test.
            gray=im.convert('L');band=gray.crop((26,360,665,425))
            hist=band.histogram(); assert sum(hist[:70])>100 and sum(hist[185:])>1000,'expected invented label contrast gone'
    if key=='source': orig=len(b)
    else:assert len(b)<orig and row['fits']==(len(b)<=row['target'])
    if key in ('hit','retry'):assert len(b)<=row['target']
    if key=='nearMiss':assert len(b)==row['target']+1
    if key=='impossible':assert row['target']==1<len(b)
    out[key]={'sha256':h(b),'bytes':len(b),'target':row['target'],'pageBoxPt':dims,'rendered':True}
for key in ('notSmaller','cancel'):
    assert m[key]['unchangedLibraryIDs'] and m[key]['sourceUnchanged']
out['transactionScope']='Android assertions for no publication, source intact, cancel; independent PDF files verify source/hit/nearMiss/impossible/retry. Fault/full storage not injected.'
for key,expected in [('formBelow','BELOW_MIN'),('formAbove','ABOVE_MAX'),('formWithin','IN_BAND')]:
    row=m[key];p=root/(key+'.jpg');assert row['file']==p.name
    b=check(p,row)
    lo,hi=row['minimum'],row['maximum']
    result='ABOVE_MAX' if len(b)>hi else 'BELOW_MIN' if len(b)<lo else 'IN_BAND'
    assert result==row['reported']==expected
    with Image.open(io.BytesIO(b)) as im:
        im.load();assert im.size==(140,60) and im.format=='JPEG'
        dpi=im.info.get('dpi');assert dpi==(200,200),dpi
    out[key]={'bytes':len(b),'minimum':lo,'maximum':hi,'outcome':expected,'pixels':[140,60],'DPI':[200,200]}
out['limitations']='Real emitted synthetic one-page grayscale fixture and three tiny JPEGs, not arbitrary PDF/scan fit, not human visual judgement or actual provider/device storage failure. No UI/instrumented receipt claim.'
(root/'compression-verification.json').write_text(json.dumps(out,indent=2))
print('PASS independently decodable measured files; source/hit/nearMiss/impossible/retry + three photo band cases.')

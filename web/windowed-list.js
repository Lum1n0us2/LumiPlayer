'use strict';

// Rows can wrap differently with long names, large fonts and metadata. Keep
// measured corrections to a typical row height, with O(log rows) prefix sums.
class RowHeights {
  constructor(count,estimate) {
    this.count=count;
    this.estimate=estimate;
    this.heights=new Float64Array(count);
    this.changes=new Float64Array(count+1);
  }
  measure(row,height) {
    const delta=height-(this.heights[row] || this.estimate);
    // A row matching the estimate still has a real height. Treating it as
    // zero would snap every partially visible row back to its top edge.
    this.heights[row]=height;
    if(!delta)return;
    for(let i=row+1;i<=this.count;i+=i&-i)this.changes[i]+=delta;
  }
  offset(row) {
    let y=row*this.estimate;
    for(let i=row;i>0;i-=i&-i)y+=this.changes[i];
    return y;
  }
  rowAt(y) {
    let lo=0,hi=this.count;
    while(hi-lo>1) {
      const mid=(lo+hi)>>1;
      if(this.offset(mid)>y)hi=mid;
      else lo=mid;
    }
    return lo;
  }
}

// Keep one screen of extra rows on each side of the viewport. Padding represents
// the measured and estimated extent of the rest of the collection.
class WindowedList {
  constructor(box,root,keyAt,bind) {
    this.box=box;
    this.root=root;
    this.keyAt=keyAt;
    this.bind=bind;
    this.size=0;
    this.first=this.end=0;
  }
  update(size,columns=1,gap=0,estimate=96) {
    this.columns=columns;
    this.gap=gap;
    this.size=size;
    this.rows=new RowHeights(Math.ceil(size/columns),estimate);
    this.draw(null,true);
  }
  item(index) {
    if(index<this.first || index>=this.end)this.draw(index);
    return this.box.children[index-this.first];
  }
  draw(target=null,refresh=false) {
    const {box,root,size,rows,columns,gap}=this;
    if(!refresh && (!size || !box.isConnected))return;
    if(!size) {
      this.first=this.end=0;
      box.style.paddingTop=box.style.paddingBottom='';
      box.replaceChildren();
      return;
    }
    const viewport=root===window?innerHeight:root.clientHeight;
    const top=(root===window?0:root.getBoundingClientRect().top)-box.getBoundingClientRect().top;
    const maxY=Math.max(0,rows.offset(rows.count)-viewport);
    const y=target===null?Math.max(0,Math.min(top,maxY)):rows.offset(Math.floor(target/columns));
    const anchor=rows.rowAt(y);
    const firstRow=rows.rowAt(y-viewport);
    const lastRow=Math.min(rows.count,rows.rowAt(y+2*viewport)+2);
    const first=firstRow*columns,end=Math.min(size,lastRow*columns);
    if(!refresh && first===this.first && end===this.end)return;
    const before=rows.offset(anchor);
    const scroll=root===window?window.scrollY:root.scrollTop;
    this.reconcile(first,end,refresh);
    // Reserve the new extent before measuring. Otherwise layout can clamp the
    // scroll position while the old (larger) set of rows is being replaced.
    box.style.paddingTop=rows.offset(firstRow)+'px';
    box.style.paddingBottom=rows.offset(rows.count)-rows.offset(lastRow)+'px';
    const heights=[];
    for(let i=0;i<end-first;i+=columns) {
      let height=0;
      for(let j=i;j<Math.min(i+columns,end-first);j++)
        height=Math.max(height,box.children[j].getBoundingClientRect().height);
      heights.push(height+gap);
    }
    if(refresh && firstRow===0 && heights[0]>gap) {
      rows.estimate=heights.slice().sort((a,b)=>a-b)[heights.length>>1];
    }
    heights.forEach((height,i)=>{if(height>gap)rows.measure(firstRow+i,height)});
    box.style.paddingTop=rows.offset(firstRow)+'px';
    box.style.paddingBottom=rows.offset(rows.count)-rows.offset(lastRow)+'px';
    // Keep the same point on screen when a previously unseen row above it
    // turns out taller/shorter than expected. Explicit jumps anchor separately.
    const height=rows.heights[anchor] || rows.estimate;
    const within=y-before<height?y-before:Math.max(0,height-1);
    const shift=rows.offset(anchor)+within-y;
    if(target===null && top>0 && Math.abs(scroll+shift-(root===window?window.scrollY:root.scrollTop))>=.75)
      root.scrollTo(0,scroll+shift);
    // The first rows can be much taller than the rest when full names are
    // enabled. Fill any uncovered part of the viewport before the next paint.
    if(target===null && lastRow<rows.count && rows.offset(lastRow)<y+shift+viewport)
      this.draw();
  }
  reconcile(first,end,refresh) {
    const {box}=this;
    const old=new Map();
    for(const node of box.children)if(node.itemKey!==undefined)old.set(node.itemKey,node);
    if(!old.size)box.replaceChildren();
    const slots=[];
    for(let i=first;i<end;i++) {
      const key=this.keyAt(i),el=old.get(key);
      if(el)old.delete(key);
      slots.push({key,el,i});
    }
    // Recycle off-screen buttons and thumbnails, never a node still bound
    // to the same key. In particular, untouched images keep their decoded data.
    const spare=[...old.values()];
    for(const node of spare)node.remove();
    let cursor=box.firstElementChild;
    for(const {key,el,i} of slots) {
      const node=el && !refresh?el:this.bind(i,el||spare.pop());
      node.itemKey=key;
      node.itemIndex=i;
      if(node!==cursor)box.insertBefore(node,cursor);
      cursor=node.nextElementSibling;
    }
    this.first=first;
    this.end=end;
  }
}

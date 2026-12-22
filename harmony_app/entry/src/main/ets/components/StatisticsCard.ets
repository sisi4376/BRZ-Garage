import { readable } from '../core/Ui';
import { INK, MUTED, hhmm } from '../core/AndroidPresentation';
interface StatItem {title:string;value:string;hint:string;}
@Component
export struct StatisticsCard {
  @Prop title:string='';
  @Prop flat:boolean=false;
  @Prop color:string='#368FB5';
  @Prop values:number[]=[];
  @Prop target:string='';
  @Prop trailingText:string='';
  @Prop note:string='';
  onOpen:(target:string)=>void=(_:string)=>{};
  private items():StatItem[] {
    const known=this.values.length>=3,distance=this.values[0],seconds=this.values[1],fuel=this.values[2];
    return [{title:'里程',value:known?(distance/1000).toFixed(1)+' km':'—',hint:''},
      {title:'驾驶时长',value:known?hhmm(seconds):'—',hint:''},
      {title:'平均油耗',value:known&&distance>0?(fuel/distance*100).toFixed(1)+' L/100km':'—',hint:known?'消耗 '+(fuel/1000).toFixed(2)+' L':'等待数据'}];
  }
  private metricAlign(index:number):TextAlign {
    return !this.flat || index===1 ? TextAlign.Center : index===0 ? TextAlign.Start : TextAlign.End;
  }
  build(){
    Column(){
      if(this.flat){Divider().strokeWidth(0.5).color('#DAE0E8')}
      Row(){
        if(!this.flat){Rect().width(3).height(66).margin({left:1}).fill(this.color).radius(3)}
        Column({space:this.flat?12:8}){
          Row(){
            Text(this.title).fontFamily('GarageSans').fontSize(this.flat?14:12).fontWeight(FontWeight.Medium).fontColor(this.flat?INK:readable(this.color)).layoutWeight(1)
            if(this.trailingText){
              Text(this.trailingText).fontFamily('GarageSans').fontSize(12).fontColor(MUTED).fontWeight(FontWeight.Medium)
            }
            if(this.target){
              Text('›').fontFamily('GarageSans').fontSize(22).fontColor(this.flat?MUTED:readable(this.color)).width(28).height(28).textAlign(this.flat?TextAlign.End:TextAlign.Center)
            }
          }.width('100%')
          Row({space:6}){
            ForEach(this.items(),(item:StatItem,index:number)=>{
              Column(){
                Text(item.title).fontFamily('GarageSans').fontSize(this.flat?11:10).fontWeight(FontWeight.Medium).fontColor(MUTED).maxLines(1).width('100%').textAlign(this.metricAlign(index))
                Text(item.value).fontFamily('GarageSans').fontSize(this.flat?16:13).minFontSize(this.flat?10:9).maxFontSize(this.flat?16:13).heightAdaptivePolicy(TextHeightAdaptivePolicy.MIN_FONT_SIZE_FIRST).maxLines(1).fontWeight(FontWeight.Medium).fontColor(this.flat?INK:readable(this.color)).width('100%').textAlign(this.metricAlign(index)).margin({top:4})
                Text(item.hint||' ').fontFamily('GarageSans').fontSize(9).minFontSize(8).maxFontSize(9).heightAdaptivePolicy(TextHeightAdaptivePolicy.MIN_FONT_SIZE_FIRST).maxLines(1).fontColor(MUTED).width('100%').textAlign(this.metricAlign(index)).margin({top:2})
              }.layoutWeight(1).padding(this.flat?0:{left:6,right:6,top:9,bottom:9}).backgroundColor(this.flat?'#00000000':'#F7F8FB').borderRadius(12)
            },(item:StatItem)=>item.title+'|'+item.value+'|'+item.hint+'|'+this.color+'|'+this.flat)
          }.width('100%')
          if(this.note){Text(this.note).fontFamily('GarageSans').fontSize(11).fontColor(MUTED).width('100%')}
        }.layoutWeight(1).padding({left:this.flat?0:13,right:this.flat?0:13,top:this.flat?14:12,bottom:this.flat?17:13})
      }.width('100%').backgroundColor(this.flat?'#00000000':'#FFFFFF').borderRadius(22)
        .shadow({radius:2,color:this.flat?'#00000000':'#12000000',offsetY:1})
    }.width('100%').margin({top:this.flat?0:10}).onClick(()=>{if(this.target)this.onOpen(this.target);})
  }
}

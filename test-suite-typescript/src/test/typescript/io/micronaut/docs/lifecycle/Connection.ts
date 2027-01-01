// tag::class[]
export class Connection {

    stopped = false;

    stop(): void { // <2>
        this.stopped = true;
    }

}
// end::class[]
